package com.agentprobe.agent;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

public interface AgentRunRepository extends JpaRepository<AgentRun, String> {

    List<AgentRun> findTop50ByOrderByCreatedAtDesc();

    List<AgentRun> findTop10ByStatusAndCreatedAtBeforeOrderByCreatedAtAsc(RunStatus status, Instant cutoff);

    @Query("""
            select r from AgentRun r
            where r.status = :status
              and (r.leaseUntil is null or r.leaseUntil < :now)
            order by r.updatedAt asc
            """)
    List<AgentRun> findStale(@Param("status") RunStatus status,
                             @Param("now") Instant now,
                             Pageable pageable);

    long countByStatus(RunStatus status);

    @Query("select avg(r.estimatedCost) from AgentRun r")
    Double averageCost();
}
