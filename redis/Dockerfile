FROM redis:8-alpine

COPY redis.conf /usr/local/etc/redis/redis.conf
COPY entrypoint.sh /usr/local/bin/entrypoint.sh
RUN chmod +x /usr/local/bin/entrypoint.sh

EXPOSE 6379

HEALTHCHECK --interval=10s --timeout=3s --retries=3 \
  CMD sh -c 'if [ -n "$REDIS_PASSWORD" ]; then redis-cli -a "$REDIS_PASSWORD" -p "${PORT:-6379}" ping; else redis-cli -p "${PORT:-6379}" ping; fi'

ENTRYPOINT ["/usr/local/bin/entrypoint.sh"]
