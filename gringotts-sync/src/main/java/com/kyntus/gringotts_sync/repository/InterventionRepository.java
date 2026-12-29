package com.kyntus.gringotts_sync.repository;

import com.kyntus.gringotts_sync.domain.Intervention;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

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

    List<Intervention> findByIdInterventionIn(List<String> idInterventions);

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

    @Query(value = "SELECT * FROM interventions WHERE detail_intervention IS NULL OR detail_intervention = '[]' OR detail_intervention = '' ORDER BY id DESC LIMIT 60", nativeQuery = true)
    List<Intervention> findInterventionsWithMissingDetailsDesc();

    @Query(value = "SELECT * FROM interventions WHERE detail_intervention IS NULL OR detail_intervention = '[]' OR detail_intervention = '' ORDER BY id ASC LIMIT 60", nativeQuery = true)
    List<Intervention> findInterventionsWithMissingDetailsAsc();

    @Query(value = "SELECT * FROM interventions WHERE detail_intervention IS NULL OR detail_intervention = '[]' OR detail_intervention = '' ORDER BY id DESC LIMIT :limit", nativeQuery = true)
    List<Intervention> findMissingDetailsDesc(@Param("limit") int limit);

    @Query(value = "SELECT * FROM interventions WHERE detail_intervention IS NULL OR detail_intervention = '[]' OR detail_intervention = '' ORDER BY id ASC LIMIT :limit", nativeQuery = true)
    List<Intervention> findMissingDetailsAsc(@Param("limit") int limit);

    @Query(value = "SELECT COUNT(*) FROM interventions WHERE detail_intervention = '{}'", nativeQuery = true)
    long countPhantoms();

    // ---------- File du Healer (:scope = périodes séparées par des virgules, '' = tout) ----------

    /** EPS jamais enrichis, mois récents d'abord. */
    @Query(value = "SELECT * FROM interventions WHERE (detail_intervention IS NULL OR detail_intervention = '' OR detail_intervention = '[]') AND (:scope = '' OR periode IS NULL OR periode = ANY(string_to_array(:scope, ','))) " +
            "ORDER BY periode DESC NULLS LAST, id DESC LIMIT :limit", nativeQuery = true)
    List<Intervention> findFreshDesc(@Param("scope") String scope, @Param("limit") int limit);

    /** EPS jamais enrichis, mois anciens d'abord. */
    @Query(value = "SELECT * FROM interventions WHERE (detail_intervention IS NULL OR detail_intervention = '' OR detail_intervention = '[]') AND (:scope = '' OR periode IS NULL OR periode = ANY(string_to_array(:scope, ','))) " +
            "ORDER BY periode ASC NULLS LAST, id ASC LIMIT :limit", nativeQuery = true)
    List<Intervention> findFreshAsc(@Param("scope") String scope, @Param("limit") int limit);

    /** Fantômes dont le ré-essai programmé est arrivé. */
    @Query(value = "SELECT * FROM interventions WHERE detail_intervention = '{}' AND COALESCE(heal_attempts, 0) < :max " +
            "AND (heal_next_at IS NULL OR heal_next_at <= now()) AND (:scope = '' OR periode IS NULL OR periode = ANY(string_to_array(:scope, ','))) " +
            "ORDER BY periode DESC NULLS LAST, id DESC LIMIT :limit", nativeQuery = true)
    List<Intervention> findRetryDue(@Param("scope") String scope, @Param("max") int max, @Param("limit") int limit);

    /** EPS modifiés chez Bytel : l'ancien détail reste visible, le nouveau est à récupérer. */
    @Query(value = "SELECT * FROM interventions WHERE detail_stale_at IS NOT NULL AND detail_intervention NOT IN ('', '[]', '{}') " +
            "AND COALESCE(heal_attempts, 0) < :max AND (heal_next_at IS NULL OR heal_next_at <= now()) " +
            "AND (:scope = '' OR periode IS NULL OR periode = ANY(string_to_array(:scope, ','))) " +
            "ORDER BY periode DESC NULLS LAST, id DESC LIMIT :limit", nativeQuery = true)
    List<Intervention> findStale(@Param("scope") String scope, @Param("max") int max, @Param("limit") int limit);

    @Query(value = "SELECT COUNT(*) FROM interventions WHERE detail_stale_at IS NOT NULL AND detail_intervention NOT IN ('', '[]', '{}') " +
            "AND COALESCE(heal_attempts, 0) < :max AND (:scope = '' OR periode IS NULL OR periode = ANY(string_to_array(:scope, ',')))", nativeQuery = true)
    long countStale(@Param("scope") String scope, @Param("max") int max);

    @Modifying
    @Transactional
    @Query(value = "UPDATE interventions SET detail_stale_at = :at, heal_attempts = 0, heal_next_at = NULL WHERE periode = :periode", nativeQuery = true)
    int markDetailsStale(@Param("periode") String periode, @Param("at") java.time.LocalDateTime at);

    /** [jamais_tentés, retry_dus, en_backoff, définitifs] dans le périmètre. */
    @Query(value = "SELECT " +
            "COUNT(*) FILTER (WHERE (detail_intervention IS NULL OR detail_intervention = '' OR detail_intervention = '[]')), " +
            "COUNT(*) FILTER (WHERE detail_intervention = '{}' AND COALESCE(heal_attempts, 0) < :max AND (heal_next_at IS NULL OR heal_next_at <= now())), " +
            "COUNT(*) FILTER (WHERE detail_intervention = '{}' AND COALESCE(heal_attempts, 0) < :max AND heal_next_at > now()), " +
            "COUNT(*) FILTER (WHERE detail_intervention = '{}' AND COALESCE(heal_attempts, 0) >= :max) " +
            "FROM interventions WHERE ((detail_intervention IS NULL OR detail_intervention = '' OR detail_intervention = '[]') OR detail_intervention = '{}') AND (:scope = '' OR periode IS NULL OR periode = ANY(string_to_array(:scope, ',')))", nativeQuery = true)
    List<Object[]> healQueueBreakdown(@Param("scope") String scope, @Param("max") int max);

    /** [periode, lignes, distincts, jamais_enrichis, fantomes_en_cours, fantomes_definitifs] */
    @Query(value = "SELECT periode, COUNT(*), COUNT(DISTINCT id_intervention), " +
            "COUNT(*) FILTER (WHERE (detail_intervention IS NULL OR detail_intervention = '' OR detail_intervention = '[]')), " +
            "COUNT(*) FILTER (WHERE detail_intervention = '{}' AND COALESCE(heal_attempts, 0) < :max), " +
            "COUNT(*) FILTER (WHERE detail_intervention = '{}' AND COALESCE(heal_attempts, 0) >= :max) " +
            "FROM interventions GROUP BY periode", nativeQuery = true)
    List<Object[]> periodAggregates(@Param("max") int max);

    /** EPS de la période que Bytel n'a pas renvoyés depuis :since (disparus / déplacés). */
    @Query(value = "SELECT COUNT(*) FROM interventions WHERE periode = :periode AND (last_seen_at IS NULL OR last_seen_at < :since)", nativeQuery = true)
    long countOrphans(@Param("periode") String periode, @Param("since") java.time.LocalDateTime since);

    List<Intervention> findByIdIntervention(String idIntervention);

    @Query(value = "SELECT COUNT(DISTINCT id_intervention) FROM interventions WHERE periode = :periode", nativeQuery = true)
    long countDistinctByPeriode(@Param("periode") String periode);

    @Query(value = "SELECT COUNT(*) FROM interventions WHERE detail_intervention IS NULL OR detail_intervention = '[]' OR detail_intervention = ''", nativeQuery = true)
    long countInterventionsWithMissingDetails();

    @Modifying
    @Transactional
    @Query(value = "UPDATE interventions SET heal_attempts = 0, heal_next_at = NULL WHERE detail_intervention = '{}'", nativeQuery = true)
    int resetFailedHeals();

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