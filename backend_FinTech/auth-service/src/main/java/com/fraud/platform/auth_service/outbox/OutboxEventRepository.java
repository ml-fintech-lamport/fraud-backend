package com.fraud.platform.auth_service.outbox;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, Long> {

    /**
     * Prend jusqu'à 50 événements à publier, dans l'ordre, et les verrouille.
     * SKIP LOCKED : si une deuxième copie du service tourne, elle saute les lignes
     * déjà prises au lieu de les publier en double.
     */
    @Query(value = "select * from outbox_events where published_at is null "
            + "order by seq limit 50 for update skip locked", nativeQuery = true)
    List<OutboxEvent> lockPending();
}