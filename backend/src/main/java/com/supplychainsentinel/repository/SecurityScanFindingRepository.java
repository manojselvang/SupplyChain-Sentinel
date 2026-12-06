package com.supplychainsentinel.repository;

import com.supplychainsentinel.entity.SecurityFinding;
import com.supplychainsentinel.entity.SecurityScanFinding;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface SecurityScanFindingRepository extends JpaRepository<SecurityScanFinding, UUID> {

    List<SecurityScanFinding> findByFindingId(UUID findingId);

    boolean existsByScanIdAndFindingId(UUID scanId, UUID findingId);

    long countByFindingId(UUID findingId);

    /**
     * Fetch all findings associated with a specific scan, ordered by creation time.
     * Used to reconstruct the response when returning a cached scan result.
     *
     * The join on ssf.finding requires the {@code finding} relationship on
     * SecurityScanFinding; f.pipelineRun is fetched eagerly here so the
     * mapper can read its id after the session closes.
     */
    @Query("SELECT f FROM SecurityScanFinding ssf JOIN ssf.finding f "
         + "LEFT JOIN FETCH f.pipelineRun "
         + "WHERE ssf.scanId = :scanId ORDER BY ssf.createdAt")
    List<SecurityFinding> findFindingsByScanId(@Param("scanId") UUID scanId);
}
