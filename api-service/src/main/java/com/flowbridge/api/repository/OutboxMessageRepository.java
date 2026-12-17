package com.flowbridge.api.repository;

import com.flowbridge.api.domain.OutboxMessage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface OutboxMessageRepository extends JpaRepository<OutboxMessage, String> {

    List<OutboxMessage> findTop50ByStatusOrderByCreatedAtAsc(String status);
}
