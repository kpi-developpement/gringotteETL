package com.kyntus.gringotts_sync.repository;

import com.kyntus.gringotts_sync.domain.Intervention;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public interface InterventionRepository extends JpaRepository<Intervention, Long> {

    @Query(value = "SELECT i FROM Intervention i WHERE " +
            "(:search IS NULL OR :search = '' OR LOWER(i.idIntervention) LIKE LOWER(CONCAT('%', :search, '%'))) AND " +
            "(:source IS NULL OR :source = 'ALL' OR i.sourceIngestion = :source OR (:source = 'INCONNUE' AND i.sourceIngestion IS NULL)) AND " +
            "(:period IS NULL OR :period = '' OR i.periode = :dbPeriod OR COALESCE(i.detailIntervention, '') LIKE CONCAT('%', :period, '%') OR COALESCE(i.payloadRecu, '') LIKE CONCAT('%', :period, '%')) " +
            "ORDER BY i.id DESC",
            countQuery = "SELECT count(i) FROM Intervention i WHERE " +
                    "(:search IS NULL OR :search = '' OR LOWER(i.idIntervention) LIKE LOWER(CONCAT('%', :search, '%'))) AND " +
                    "(:source IS NULL OR :source = 'ALL' OR i.sourceIngestion = :source OR (:source = 'INCONNUE' AND i.sourceIngestion IS NULL)) AND " +
                    "(:period IS NULL OR :period = '' OR i.periode = :dbPeriod OR COALESCE(i.detailIntervention, '') LIKE CONCAT('%', :period, '%') OR COALESCE(i.payloadRecu, '') LIKE CONCAT('%', :period, '%'))")
    Page<Intervention> findFilteredInterventions(
            @Param("search") String search,
            @Param("source") String source,
            @Param("period") String period,
            @Param("dbPeriod") String dbPeriod,
            Pageable pageable
    );

    // 🚀 L'FIX HNA: Bdalna l'condition d'periode l'IN clause bach idkhlou fiha bzaf d les mois
    @Query("SELECT i.id FROM Intervention i WHERE " +
            "(:source IS NULL OR :source = 'ALL' OR i.sourceIngestion = :source OR (:source = 'INCONNUE' AND i.sourceIngestion IS NULL)) AND " +
            "(:hasPeriods = false OR i.periode IN :dbPeriods) AND " +
            "(:type IS NULL OR :type = 'ALL' OR i.typeIntervention = :type OR " +
            "(:type = 'RACC' AND COALESCE(i.detailIntervention, '') LIKE '%QualificationRaccordement%') OR " +
            "(:type = 'SAV' AND COALESCE(i.detailIntervention, '') LIKE '%QualificationSAV%') OR " +
            "(:type = 'RZO' AND COALESCE(i.detailIntervention, '') LIKE '%QualificationReseau%')) " +
            "ORDER BY i.id DESC")
    List<Long> findIdsForExport(
            @Param("source") String source,
            @Param("hasPeriods") boolean hasPeriods,
            @Param("dbPeriods") List<String> dbPeriods,
            @Param("type") String type
    );

    List<Intervention> findByPeriode(String periode);

    @Modifying
    @Transactional
    @Query(value = "TRUNCATE TABLE interventions CASCADE", nativeQuery = true)
    void truncateInterventions();

    @Modifying
    @Transactional
    @Query(value = "DELETE FROM interventions a USING interventions b WHERE a.id > b.id AND a.id_intervention = b.id_intervention", nativeQuery = true)
    int deleteDuplicates();

    @Modifying
    @Transactional
    @Query(value = "DELETE FROM interventions WHERE id > (SELECT MAX(id) FROM (SELECT id FROM interventions ORDER BY id ASC LIMIT :keepCount) AS temp)", nativeQuery = true)
    int deleteExcessRecords(@Param("keepCount") int keepCount);

    @Query(value = "SELECT id FROM (SELECT id, ROW_NUMBER() OVER (PARTITION BY id_intervention ORDER BY CASE WHEN detail_intervention IS NOT NULL AND detail_intervention != '[]' THEN 1 ELSE 2 END, id ASC) as rn FROM interventions) t WHERE t.rn > 1 LIMIT 1000", nativeQuery = true)
    List<Long> findDuplicateIds();

    @Modifying
    @Transactional
    @Query(value = "DELETE FROM actions_log WHERE intervention_id IN :ids", nativeQuery = true)
    void deleteLogsByIds(@Param("ids") List<Long> ids);

    @Modifying
    @Transactional
    @Query(value = "DELETE FROM interventions WHERE id IN :ids", nativeQuery = true)
    int deleteInterventionsByIds(@Param("ids") List<Long> ids);

    String DETAIL_TO_FETCH = "(i.detailIntervention IS NULL OR i.detailIntervention IN ('', '[]', '{}') OR i.detailStale = true) " +
            "AND (i.detailNextTry IS NULL OR i.detailNextTry <= :now) ";

    @Query("SELECT i FROM Intervention i WHERE " + DETAIL_TO_FETCH +
            "ORDER BY COALESCE(i.periode, '') DESC, COALESCE(i.detailAttempts, 0) ASC, i.id DESC")
    List<Intervention> findDetailsToFetchRecentPeriodsFirst(@Param("now") LocalDateTime now, Pageable pageable);

    @Query("SELECT i FROM Intervention i WHERE " + DETAIL_TO_FETCH + "ORDER BY i.id DESC")
    List<Intervention> findDetailsToFetchDesc(@Param("now") LocalDateTime now, Pageable pageable);

    @Query("SELECT i FROM Intervention i WHERE " + DETAIL_TO_FETCH + "ORDER BY i.id ASC")
    List<Intervention> findDetailsToFetchAsc(@Param("now") LocalDateTime now, Pageable pageable);

    @Query("SELECT COUNT(i) FROM Intervention i WHERE " + DETAIL_TO_FETCH)
    long countDetailsToFetch(@Param("now") LocalDateTime now);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM Intervention i WHERE i.idIntervention IN :epsIds ORDER BY i.id")
    List<Intervention> lockByIdInterventionIn(@Param("epsIds") List<String> epsIds);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM Intervention i WHERE i.id IN :ids ORDER BY i.id")
    List<Intervention> lockByIds(@Param("ids") List<Long> ids);

    @Modifying
    @Transactional
    @Query(value = "UPDATE interventions SET detail_next_try = NULL, detail_attempts = 0, " +
            "detail_intervention = CASE WHEN detail_intervention = '{}' THEN NULL ELSE detail_intervention END " +
            "WHERE detail_intervention = '{}' OR detail_next_try IS NOT NULL", nativeQuery = true)
    int resetFailedHeals();

    @Modifying
    @Transactional
    @Query("UPDATE Intervention i SET i.detailStale = true, i.detailAttempts = 0, i.detailNextTry = NULL WHERE i.periode = :period")
    int markDetailsStale(@Param("period") String period);

    @Modifying
    @Transactional
    @Query(value = "DELETE FROM actions_log WHERE intervention_id IN (SELECT id FROM interventions WHERE periode = :dbPeriod OR detail_intervention LIKE CONCAT('%', :period, '%') OR payload_recu LIKE CONCAT('%', :period, '%'))", nativeQuery = true)
    void deleteLogsByPeriodNative(@Param("period") String period, @Param("dbPeriod") String dbPeriod);

    @Modifying
    @Transactional
    @Query(value = "DELETE FROM interventions WHERE periode = :dbPeriod OR detail_intervention LIKE CONCAT('%', :period, '%') OR payload_recu LIKE CONCAT('%', :period, '%')", nativeQuery = true)
    int deleteInterventionsByPeriodNative(@Param("period") String period, @Param("dbPeriod") String dbPeriod);

    @Modifying
    @Transactional
    @Query(value = "UPDATE interventions SET periode = REPLACE(SUBSTRING(payload_recu FROM '\"periode\":\"([^\"]+)\"'), '-', '_') WHERE payload_recu LIKE '%\"periode\":\"%' AND periode != REPLACE(SUBSTRING(payload_recu FROM '\"periode\":\"([^\"]+)\"'), '-', '_')", nativeQuery = true)
    int fixMismatchedPeriods();
}