package io.github.adicefo.tracewell.apikey;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ApiKeyRepository extends JpaRepository<ApiKey, UUID> {

    /** Ingestion entry point: the caller still has to compare the hash and check revocation. */
    Optional<ApiKey> findByKeyPrefix(String keyPrefix);

    List<ApiKey> findAllByProjectIdOrderByCreatedAtAsc(UUID projectId);

    Optional<ApiKey> findByIdAndProjectId(UUID id, UUID projectId);

    /**
     * A single UPDATE instead of load-modify-save, because ingestion calls this on hot paths.
     * The {@code < :usedAt} guard makes it a no-op when a newer time is already stored,
     * so concurrent batches never move the value backwards.
     */
    @Modifying
    @Query("""
            update ApiKey k set k.lastUsedAt = :usedAt
            where k.id = :id and (k.lastUsedAt is null or k.lastUsedAt < :usedAt)
            """)
    int touchLastUsed(@Param("id") UUID id, @Param("usedAt") Instant usedAt);
}
