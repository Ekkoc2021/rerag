#!/bin/sh
set -eu
umask 077
cd /etc/rerag/demo
if [ ! -s lab.redis.password ]; then
    openssl rand -hex 32 >lab.redis.password
fi
{
    printf 'requirepass '
    cat lab.redis.password
    printf '\nsave ""\nappendonly no\nmaxmemory 96mb\nmaxmemory-policy allkeys-lru\n'
} > redis.conf.next
chmod 444 lab.redis.password redis.conf.next
mv redis.conf.next redis.conf
