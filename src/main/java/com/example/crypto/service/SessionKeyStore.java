package com.example.crypto.service;

import com.example.crypto.config.CryptoProperties;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.security.KeyPair;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class SessionKeyStore {

    private record SessionEntry(KeyPair keyPair, Instant createdAt) {}

    private final ConcurrentHashMap<String, SessionEntry> store = new ConcurrentHashMap<>();
    private final Duration ttl;
    private final int maxActive;

    public SessionKeyStore(CryptoProperties properties) {
        this.ttl = Duration.ofMinutes(properties.getSession().getTtlMinutes());
        this.maxActive = properties.getSession().getMaxActive();
    }

    public String store(KeyPair keyPair) {
        if (store.size() >= maxActive) {
            throw new IllegalStateException("Maximum active sessions reached (" + maxActive + ")");
        }
        String sessionId = UUID.randomUUID().toString();
        store.put(sessionId, new SessionEntry(keyPair, Instant.now()));
        return sessionId;
    }

    public Optional<KeyPair> getAndRemove(String sessionId) {
        SessionEntry entry = store.remove(sessionId);
        if (entry == null) {
            return Optional.empty();
        }
        if (!Instant.now().isBefore(entry.createdAt().plus(ttl))) {
            return Optional.empty(); // expired
        }
        return Optional.of(entry.keyPair());
    }

    @Scheduled(fixedRate = 60_000)
    public void purgeExpired() {
        Instant cutoff = Instant.now().minus(ttl);
        store.entrySet().removeIf(e -> e.getValue().createdAt().isBefore(cutoff));
    }

    // Visible for testing
    int size() {
        return store.size();
    }
}
