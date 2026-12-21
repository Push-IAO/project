package com.tomato.service;

import com.tomato.advice.ApiException;
import com.tomato.config.RedisKeys;
import com.tomato.config.TomatoConfig;
import com.tomato.dtos.EvalDtos.EvalActorDto;
import com.tomato.dtos.EvalDtos.EvalActorsRequest;
import com.tomato.dtos.EvalDtos.EvalActorsResponse;
import com.tomato.dtos.EvalDtos.EvalRiderDto;
import com.tomato.entities.ActorEntity;
import com.tomato.entities.RestaurantEntity;
import com.tomato.entities.RiderEntity;
import com.tomato.entities.Role;
import com.tomato.repositories.ActorRepository;
import com.tomato.repositories.RestaurantRepository;
import com.tomato.repositories.RiderRepository;
import com.tomato.utils.UuidV7;
import io.quarkus.redis.datasource.ReactiveRedisDataSource;
import io.quarkus.redis.datasource.hash.ReactiveHashCommands;
import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@ApplicationScoped
public class EvalActorService {

    private static final Logger LOG = Logger.getLogger(EvalActorService.class);
    private static final int RIDER_META_TTL_SECONDS = 86_400;

    @Inject
    TomatoConfig config;

    @Inject
    AuthService authService;

    @Inject
    ActorRepository actorRepository;

    @Inject
    RestaurantRepository restaurantRepository;

    @Inject
    RiderRepository riderRepository;

    @Inject
    ReactiveRedisDataSource reactiveRedis;

    @Transactional
    public EvalActorsResponse provision(EvalActorsRequest req) {
        if (!config.eval().enabled()) {
            throw ApiException.notFound("NOT_FOUND", "Eval endpoint is disabled");
        }

        int riderCapacity = req.rider_capacity() != null ? req.rider_capacity() : 2;
        double lat = req.near().lat();
        double lng = req.near().lng();
        Instant now = Instant.now();

        List<ActorEntity> actors = new ArrayList<>(req.riders() + req.restaurants() + req.customers());
        List<RiderEntity> riderEntities = new ArrayList<>(req.riders());
        List<RestaurantEntity> restaurantEntities = new ArrayList<>(req.restaurants());

        List<EvalRiderDto> riderDtos = new ArrayList<>(req.riders());
        List<EvalActorDto> restaurantDtos = new ArrayList<>(req.restaurants());
        List<EvalActorDto> customerDtos = new ArrayList<>(req.customers());

        for (int i = 0; i < req.riders(); i++) {
            UUID id = UuidV7.next();
            actors.add(newActor(id, Role.RIDER, "eval-rider-" + i, now));
            RiderEntity rider = new RiderEntity();
            rider.id = id;
            rider.capacity = riderCapacity;
            rider.activeOrders = 0;
            rider.online = false;
            rider.lastLat = lat;
            rider.lastLng = lng;
            riderEntities.add(rider);
            riderDtos.add(new EvalRiderDto(id, authService.mintToken(id, Role.RIDER, id.toString()), riderCapacity));
        }

        for (int i = 0; i < req.restaurants(); i++) {
            UUID id = UuidV7.next();
            actors.add(newActor(id, Role.RESTAURANT, "eval-restaurant-" + i, now));
            RestaurantEntity restaurant = new RestaurantEntity();
            restaurant.id = id;
            restaurant.name = "Eval Restaurant " + (i + 1);
            restaurant.lat = lat;
            restaurant.lng = lng;
            restaurant.createdAt = now;
            restaurantEntities.add(restaurant);
            restaurantDtos.add(new EvalActorDto(id, authService.mintToken(id, Role.RESTAURANT, id.toString())));
        }

        for (int i = 0; i < req.customers(); i++) {
            UUID id = UuidV7.next();
            actors.add(newActor(id, Role.CUSTOMER, "eval-customer-" + i, now));
            customerDtos.add(new EvalActorDto(id, authService.mintToken(id, Role.CUSTOMER, id.toString())));
        }

        // Batched inserts with UUIDv7 keys reduce DB round trips dramatically.
        actorRepository.persistBatch(actors);
        riderRepository.persistBatch(riderEntities);
        restaurantRepository.persistBatch(restaurantEntities);

        // Pipelined Redis seeding while keeping riders OFFLINE until their first location ping.
        if (!riderDtos.isEmpty()) {
            try {
                ReactiveHashCommands<String, String, String> hash = reactiveRedis.hash(String.class);
                var keys = reactiveRedis.key(String.class);
                List<Uni<Void>> ops = new ArrayList<>(riderDtos.size() * 2);
                for (EvalRiderDto rider : riderDtos) {
                    String metaKey = RedisKeys.riderMeta(rider.id());
                    ops.add(hash.hset(metaKey, Map.of(
                            "capacity", String.valueOf(rider.capacity()),
                            "active_orders", "0",
                            "online", "0"
                    )).replaceWithVoid());
                    ops.add(keys.expire(metaKey, RIDER_META_TTL_SECONDS).replaceWithVoid());
                }
                Uni.join().all(ops).andCollectFailures().await().indefinitely();
            } catch (RuntimeException e) {
                LOG.warnf("Could not pre-seed rider meta in Redis: %s", e.getMessage());
            }
        }

        return new EvalActorsResponse(riderDtos, restaurantDtos, customerDtos);
    }

    private static ActorEntity newActor(UUID id, Role role, String label, Instant now) {
        ActorEntity actor = new ActorEntity();
        actor.id = id;
        actor.role = role;
        actor.displayName = label;
        actor.createdAt = now;
        return actor;
    }
}
