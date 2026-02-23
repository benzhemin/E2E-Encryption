package com.example.crypto.service;

import com.example.crypto.config.CryptoProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SessionKeyStoreTest {

    private SessionKeyStore store;

    @BeforeEach
    void setUp() {
        CryptoProperties props = createProps(5, 3);
        store = new SessionKeyStore(props);
    }

    @Test
    void storeAndRetrieve() throws Exception {
        KeyPair kp = generateKeyPair();
        String sessionId = store.store(kp);

        Optional<KeyPair> result = store.getAndRemove(sessionId);
        assertThat(result).isPresent();
        assertThat(result.get().getPublic()).isEqualTo(kp.getPublic());
    }

    @Test
    void singleUse_secondGetReturnsEmpty() throws Exception {
        KeyPair kp = generateKeyPair();
        String sessionId = store.store(kp);

        assertThat(store.getAndRemove(sessionId)).isPresent();
        assertThat(store.getAndRemove(sessionId)).isEmpty(); // consumed
    }

    @Test
    void unknownSessionReturnsEmpty() {
        assertThat(store.getAndRemove("nonexistent")).isEmpty();
    }

    @Test
    void maxActiveEnforced() throws Exception {
        store.store(generateKeyPair());
        store.store(generateKeyPair());
        store.store(generateKeyPair()); // maxActive = 3

        assertThatThrownBy(() -> store.store(generateKeyPair()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Maximum active sessions");
    }

    @Test
    void expiredSessionReturnsEmpty() throws Exception {
        // Use 0-minute TTL to make sessions immediately expire
        CryptoProperties props = createProps(0, 100);
        SessionKeyStore shortTtlStore = new SessionKeyStore(props);

        KeyPair kp = generateKeyPair();
        String sessionId = shortTtlStore.store(kp);

        // Session should be expired immediately with 0-minute TTL
        Optional<KeyPair> result = shortTtlStore.getAndRemove(sessionId);
        assertThat(result).isEmpty();
    }

    @Test
    void purgeExpiredRemovesOldEntries() throws Exception {
        CryptoProperties props = createProps(0, 100);
        SessionKeyStore shortTtlStore = new SessionKeyStore(props);

        shortTtlStore.store(generateKeyPair());
        shortTtlStore.store(generateKeyPair());
        assertThat(shortTtlStore.size()).isEqualTo(2);

        shortTtlStore.purgeExpired();
        assertThat(shortTtlStore.size()).isEqualTo(0);
    }

    private static CryptoProperties createProps(int ttlMinutes, int maxActive) {
        CryptoProperties props = new CryptoProperties();
        props.setMasterKey("dGhpcyBpcyBhIDMyLWJ5dGUga2V5ISEhMTIzNDU2Nzg=");
        CryptoProperties.Session session = new CryptoProperties.Session();
        session.setTtlMinutes(ttlMinutes);
        session.setMaxActive(maxActive);
        props.setSession(session);
        return props;
    }

    private static KeyPair generateKeyPair() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        return kpg.generateKeyPair();
    }
}
