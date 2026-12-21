#!/bin/sh
set -e

PORT="${PORT:-6379}"
ARGS="--port ${PORT}"

if [ -n "${REDIS_PASSWORD}" ]; then
  ARGS="${ARGS} --requirepass ${REDIS_PASSWORD}"
fi

exec redis-server /usr/local/etc/redis/redis.conf ${ARGS}
