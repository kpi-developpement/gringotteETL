package com.kyntus.gringotts_sync.domain;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.DynamicUpdate;
import java.time.LocalDateTime;
import java.util.List;

@Entity
@Table(name = "interventions", indexes = {
        @Index(name = "idx_interventions_id_intervention", columnList = "id_intervention"),
        @Index(name = "idx_interventions_periode", columnList = "periode")
})
@DynamicUpdate // La Time Machine et le Healer écrivent des colonnes différentes de la même ligne
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Intervention {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @JsonProperty("id")
    private Long id;

    @JsonAlias({"id_intervention", "identifiant"})
    @Column(name = "id_intervention", nullable = false)
    private String idIntervention;

    @JsonProperty("environment")
    private String environment;

    @JsonProperty("etat")
    private String etat;

    @JsonProperty("date_modification_etat")
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    @Column(name = "date_modification_etat")
    private LocalDateTime dateModificationEtat;

    @JsonProperty("type_intervention")
    @Column(name = "type_intervention")
    private String typeIntervention;

    @JsonProperty("mainteneur")
    private String mainteneur;

    @JsonProperty("action_kyntus")
    @Column(name = "action_kyntus")
    private String actionKyntus;

    @JsonProperty("action_at")
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    @Column(name = "action_at")
    private LocalDateTime actionAt;

    @JsonProperty("created_at")
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @JsonProperty("updated_at")
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @JsonProperty("payload_recu")
    @Column(name = "payload_recu", columnDefinition = "TEXT")
    private String payloadRecu;

    @JsonProperty("detail_intervention")
    @Column(name = "detail_intervention", columnDefinition = "TEXT")
    private String detailIntervention;

    /** true : l'EPS a changé chez Bouygues depuis la dernière récupération du détail. */
    @JsonIgnore
    @Column(name = "detail_stale")
    private Boolean detailStale;

    @JsonIgnore
    @Column(name = "detail_attempts")
    private Integer detailAttempts;

    @JsonIgnore
    @Column(name = "detail_next_try")
    private LocalDateTime detailNextTry;

    @JsonProperty("source_ingestion")
    @Column(name = "source_ingestion")
    private String sourceIngestion;

    @JsonProperty("periode")
    @Column(name = "periode")
    private String periode;

    @JsonProperty("actions_log")
    @OneToMany(cascade = CascadeType.ALL, fetch = FetchType.LAZY)
    @JoinColumn(name = "intervention_id")
    private List<ActionLog> actionsLog;
}