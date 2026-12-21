package com.tomato.service;

import com.tomato.advice.ApiException;
import com.tomato.config.RedisKeys;
import com.tomato.config.RedisScripts;
import com.tomato.config.TomatoConfig;
import com.tomato.dtos.OrderDtos.OrderTrackingEvent;
import com.tomato.dtos.RiderDtos.AcceptOfferResponse;
import com.tomato.dtos.RiderDtos.DeclineOfferResponse;
import com.tomato.dtos.RiderDtos.LiveRiderMeta;
import com.tomato.dtos.RiderDtos.RiderOfferItem;
import com.tomato.dtos.RiderDtos.RiderOffersResponse;
import com.tomato.entities.DispatchOfferEntity;
import com.tomato.entities.OfferStatus;
import com.tomato.entities.OrderStatus;
import com.tomato.entities.PaymentStatus;
import com.tomato.repositories.DispatchOfferRepository;
import com.tomato.repositories.DispatchOfferRepository.PendingOfferMeta;
import com.tomato.repositories.OrderRepository;
import com.tomato.repositories.RiderRepository;
import com.tomato.utils.EtaCalculator;
import com.tomato.utils.EtaCalculator.EtaEstimate;
import io.quarkus.redis.datasource.RedisDataSource;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@ApplicationScoped
public class OfferService {

    private static final Logger LOG = Logger.getLogger(OfferService.class);
    private static final int ASSIGNED_TTL_SECONDS = 21_600;

    @Inject
    TomatoConfig config;

    @Inject
    DispatchOfferRepository offerRepository;

    @Inject
    RiderRepository riderRepository;

    @Inject
    OrderRepository orderRepository;

    @Inject
    RiderLocationService locationService;

    @Inject
    DispatchQueueService queueService;

    @Inject
    SurgeService surgeService;

    @Inject
    TrackingHubService trackingHub;

    @Inject
    RedisLuaExecutor lua;

    @Inject
    RedisDataSource redis;

    public RiderOffersResponse getActiveOffers(UUID riderId) {
        // Fast path: skip Postgres when Redis knows this rider has no pending offers.
        try {
            if (redis.set(String.class).scard(RedisKeys.riderPendingOffers(riderId)) == 0L) {
                return new RiderOffersResponse(List.of());
            }
        } catch (RuntimeException e) {
            LOG.warnf("Pending offers Redis fast-path unavailable for rider %s: %s", riderId, e.getMessage());
        }

        List<DispatchOfferEntity> entities = offerRepository.findActiveOffersForRider(riderId, Instant.now());
        List<RiderOfferItem> items = entities.stream()
                .map(e -> new RiderOfferItem(
                        e.id, e.orderId, e.status, e.distanceKm, e.expiresAt,
                        e.batchGroupId, e.routeDetourKm, e.surgeMultiplier, e.batchGroupId != null
                ))
                .toList();
        return new RiderOffersResponse(items);
    }

    /**
     * Atomically accepts an offer under concurrent dispatch races with strict lock ordering:
     * 1) Read-only check that offer is PENDING, owned by riderId, and unexpired.
     * 2) Lock/update `orders` FIRST (serializes all competing riders on 1 row — zero deadlocks).
     * 3) Atomically increment rider `active_orders` only if `< capacity`.
     * 4) Mark winning offer ACCEPTED, propagate batch_group_id if batched, and cancel sibling offers.
     */
    @Transactional
    public AcceptOfferResponse acceptOffer(UUID riderId, UUID offerId) {
        Instant now = Instant.now();

        PendingOfferMeta offerMeta = offerRepository.findPendingOfferMetaForRider(offerId, riderId, now)
                .orElseThrow(() -> ApiException.conflict("OFFER_UNAVAILABLE", "Offer is expired, already handled, or does not belong to rider"));
        UUID orderId = offerMeta.orderId();

        if (!orderRepository.atomicAssignRider(orderId, riderId, offerMeta.batchGroupId(), offerMeta.surgeMultiplier(), now)) {
            throw ApiException.conflict("ORDER_ALREADY_ASSIGNED", "Order is already assigned to another rider or no longer READY");
        }

        if (!riderRepository.atomicIncrementActiveOrders(riderId)) {
            throw ApiException.conflict("RIDER_AT_CAPACITY", "Rider has reached maximum active order capacity");
        }

        if (offerRepository.atomicAcceptOffer(offerId, riderId, now).isEmpty()) {
            throw ApiException.conflict("OFFER_UNAVAILABLE", "Offer is expired, already handled, or does not belong to rider");
        }

        if (offerMeta.batchGroupId() != null) {
            orderRepository.assignBatchGroupToRiderActiveOrders(riderId, offerMeta.batchGroupId());
        }

        List<DispatchOfferRepository.OfferRiderRef> cancelledRefs =
                offerRepository.cancelOtherPendingOffersReturningRefs(orderId, offerId, now);

        int activeOrders = riderRepository.findCapacityView(riderId)
                .map(RiderRepository.RiderCapacityView::activeOrders)
                .orElse(1);

        Optional<OrderRepository.OrderDispatchSummary> summary = orderRepository.findDispatchSummary(orderId);

        try {
            lua.eval(
                    RedisScripts.COMMIT_OFFER_ACCEPT,
                    List.of(
                            RedisKeys.dispatchAssigned(orderId),
                            RedisKeys.riderMeta(riderId),
                            RedisKeys.DISPATCH_OFFER_DEADLINES,
                            RedisKeys.dispatchOffer(offerId),
                            RedisKeys.riderActiveOrders(riderId)
                    ),
                    List.of(
                            riderId.toString(),
                            RedisKeys.offerDeadlineMember(offerId, orderId, riderId),
                            orderId.toString(),
                            Integer.toString(ASSIGNED_TTL_SECONDS)
                    )
            );
            redis.set(String.class).srem(RedisKeys.riderPendingOffers(riderId), offerId.toString());
            for (DispatchOfferRepository.OfferRiderRef ref : cancelledRefs) {
                redis.set(String.class).srem(RedisKeys.riderPendingOffers(ref.riderId()), ref.offerId().toString());
            }
            summary.ifPresent(o -> {
                locationService.cacheActiveOrderCoords(
                        riderId, orderId, OrderStatus.READY,
                        o.pickupLat(), o.pickupLng(), o.dropoffLat(), o.dropoffLng()
                );
                surgeService.clearReadyDemand(orderId, o.pickupLat(), o.pickupLng());
            });
        } catch (RuntimeException e) {
            LOG.warnf("Redis sync warning after accepting offer %s: %s", offerId, e.getMessage());
        }

        EtaEstimate eta = null;
        Optional<LiveRiderMeta> meta = locationService.getLiveMeta(riderId);
        if (summary.isPresent() && meta.isPresent()) {
            OrderRepository.OrderDispatchSummary o = summary.get();
            LiveRiderMeta m = meta.get();
            eta = EtaCalculator.estimatePickupAndDropoff(
                    m.lat(), m.lng(),
                    o.pickupLat(), o.pickupLng(),
                    o.dropoffLat(), o.dropoffLng(),
                    config.dispatch().avgSpeedKmh(),
                    config.dispatch().roadFactor(),
                    now
            );
        }

        trackingHub.publish(new OrderTrackingEvent(
                "status",
                orderId,
                OrderStatus.READY,
                PaymentStatus.SUCCEEDED,
                riderId,
                meta.map(LiveRiderMeta::lat).orElse(null),
                meta.map(LiveRiderMeta::lng).orElse(null),
                meta.map(LiveRiderMeta::online).orElse(true),
                eta != null ? eta.etaSeconds() : null,
                eta != null ? eta.etaAt() : null,
                now
        ));

        return new AcceptOfferResponse(
                offerId,
                orderId,
                riderId,
                "ACCEPTED",
                activeOrders,
                eta != null ? eta.etaSeconds() : null,
                eta != null ? eta.etaAt() : null,
                offerMeta.batchGroupId(),
                offerMeta.routeDetourKm(),
                offerMeta.surgeMultiplier()
        );
    }

    @Transactional
    public DeclineOfferResponse declineOffer(UUID riderId, UUID offerId) {
        Instant now = Instant.now();
        UUID orderId = offerRepository.atomicDeclineOffer(offerId, riderId, now)
                .orElseThrow(() -> ApiException.conflict("OFFER_UNAVAILABLE", "Offer is no longer pending"));

        try {
            redis.sortedSet(String.class).zrem(
                    RedisKeys.DISPATCH_OFFER_DEADLINES,
                    RedisKeys.offerDeadlineMember(offerId, orderId, riderId)
            );
            redis.key(String.class).del(RedisKeys.dispatchOffer(offerId));
            redis.set(String.class).srem(RedisKeys.riderPendingOffers(riderId), offerId.toString());
            queueService.enqueueOrder(orderId, 1);
        } catch (RuntimeException e) {
            LOG.warnf("Redis cleanup warning after declining offer %s: %s", offerId, e.getMessage());
        }

        return new DeclineOfferResponse(offerId, orderId, OfferStatus.DECLINED);
    }
}
