package com.urbanmicrocad.common.security;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles({"prod", "redis", "test"})
class RedisProfileTest {
    @Test
    void wiresTheSharedBlacklistWithoutConnectingToRedis(
            @Autowired TokenBlacklist blacklist,
            @Autowired RedisConnectionFactory factory,
            @Autowired StringRedisTemplate template) {
        assertThat(blacklist).isInstanceOf(TokenBlacklist.RedisTokenBlacklist.class);
        assertThat(template.getConnectionFactory()).isSameAs(factory);
    }
}
