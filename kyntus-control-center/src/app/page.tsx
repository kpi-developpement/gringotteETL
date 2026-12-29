'use client';

import Link from 'next/link';
import { useState } from 'react';
import s from '../components/cc/cc.module.css';
import Shell from '../components/cc/Shell';
import EventsTable from '../components/cc/EventsTable';
import Maintenance from '../components/cc/Maintenance';
import Pipeline from '../components/cc/Pipeline';
import { PeriodMatrix, PeriodPanel } from '../components/cc/Periods';
import { PhaseSummary, ScopeCard } from '../components/cc/Phases';
import { useLive, useToast } from '../components/cc/hooks';
import { Card, CardHead, cx, fmtDur, Kpi, Ring, StatusDot, Toast } from '../components/cc/widgets';
import { IBolt, IClock, IDb, IGrid, IRadar, IRobot, IShield } from '../components/cc/icons';
import { setAutopilot, setQuota } from '../services/api';

export default function MissionControl() {
  const { stats, healer, periods, refreshAll } = useLive();
  const { toast, show } = useToast();
  const [selected, setSelected] = useState<string>('');

  const ap = stats?.autopilot;
  const isRunning = !!stats?.is_running;
  const passPct = ap?.completeness ?? 0;
  const scoped = periods.filter(r => r.in_scope);
  const totalGap = scoped.reduce((a, r) => a + (r.gap || 0), 0);
  const gapPeriods = scoped.filter(r => r.gap > 0).length;
  const alerts24 = (stats?.event_counts_24h?.WARN || 0) + (stats?.event_counts_24h?.ERROR || 0);
  const periodNames = periods.map(p => p.period);
  const selRow = periods.find(p => p.period === selected);

  const toggleAuto = async () => {
    const res = await setAutopilot(!ap?.enabled);
    show(res?.enabled ? 'AutoPilot activé — prise en main dans moins de 30s.' : 'AutoPilot désactivé.');
    refreshAll();
  };

  return (
    <Shell stats={stats} healer={healer}>
      {/* ================= HERO ================= */}
      <div className={s.heroGrid}>
        <Card accent="violet" glow>
          <CardHead
            icon={<IRobot />}
            title="AutoPilot"
            sub={ap?.status || 'Connexion…'}
            right={<button aria-label="AutoPilot" className={cx(s.toggle, ap?.enabled && s.toggleOn)} onClick={toggleAuto} />}
          />
          <div className={s.core}>
            <div className={cx(s.orbit, s.orbit1)}><span className={cx(s.satellite, !isRunning && s.satOff)} style={{ ['--sat' as string]: 'var(--cyan)' }} /></div>
            <div className={cx(s.orbit, s.orbit2)}><span className={cx(s.satellite, !healer?.running && s.satOff)} style={{ ['--sat' as string]: 'var(--emerald)' }} /></div>
            <div className={cx(s.orbit, s.orbit3)}><span className={cx(s.satellite, !ap?.enabled && s.satOff)} style={{ ['--sat' as string]: 'var(--violet)' }} /></div>
            <div className={s.coreRing}><Ring value={passPct} /></div>
            <div className={s.coreInner}>
              <div className={s.coreLabel}>COMPLÉTUDE</div>
              <div className={s.coreValue}>{passPct}%</div>
              <div className={s.coreHint}>{ap ? `${ap.periods_complete} / ${ap.periods_total} périodes complètes` : '…'}</div>
            </div>
          </div>
          <div className={s.coreLegend}>
            <span className={s.legendItem}><span className={s.legendSwatch} style={{ background: 'var(--cyan)' }} />Time Machine</span>
            <span className={s.legendItem}><span className={s.legendSwatch} style={{ background: 'var(--emerald)' }} />Healer</span>
            <span className={s.legendItem}><span className={s.legendSwatch} style={{ background: 'var(--violet)' }} />AutoPilot</span>
          </div>
          <div className={s.progressMeta} style={{ marginTop: 14 }}>
            <span>{ap?.scope_label || '—'} · {ap?.scope_start || ''}</span>
            <span>Tick : {ap?.last_tick || '—'}</span>
          </div>
        </Card>

        <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
          <div className={s.kpiGrid}>
            <Kpi label="Base locale" value={stats?.total_interventions_local || 0} icon={<IDb />} accent="cyan" sub="interventions stockées" delay={0} />
            <Kpi label="Périodes complètes" value={ap?.periods_complete || 0} suffix={`/ ${ap?.periods_total || 0}`} icon={<IGrid />} accent="violet" sub={`3 phases vertes · ${ap?.scope_label || ''}`} delay={60} />
            <Kpi label="EPS manquants" value={totalGap} icon={<IRadar />} accent={totalGap > 0 ? 'amber' : 'emerald'}
              sub={gapPeriods > 0 ? `${gapPeriods} période(s) · constat après scan complet` : 'Aucun trou détecté'} delay={120} />
            <Kpi label="Healer" value={healer?.rate_per_min || 0} suffix="/min" icon={<IShield />} accent="emerald"
              sub={healer ? `${healer.enriched.toLocaleString('fr-FR')} enrichis · ${(healer.recovered || 0).toLocaleString('fr-FR')} sauvés au 2e essai` : '…'} delay={180} />
            <Kpi label="File Healer" value={healer?.queue || 0} icon={<IShield />} accent="cyan"
              sub={healer && healer.rate_per_min > 0 && healer.queue > 0
                ? `vidée dans ~${fmtDur(Math.round((healer.queue / healer.rate_per_min) * 60))}`
                : `${(healer?.backoff || 0).toLocaleString('fr-FR')} en ré-essai programmé · ${(healer?.definitive || 0).toLocaleString('fr-FR')} définitifs`} delay={240} />
            <Kpi label="Alertes 24h" value={alerts24} icon={<IBolt />} accent={alerts24 > 0 ? 'rose' : 'emerald'}
              sub={`${stats?.event_counts_24h?.ERROR || 0} erreurs · ${stats?.event_counts_24h?.WARN || 0} alertes`} delay={300} />
          </div>

          <Card accent="rose" style={{ padding: 16 }}>
            <div className={s.row} style={{ justifyContent: 'space-between' }}>
              <div className={s.row}>
                <StatusDot state={ap?.bytel_paused ? 'err' : 'live'} />
                <span style={{ fontWeight: 800, fontSize: '0.82rem' }}>Bouclier Bytel</span>
              </div>
              <span className={s.mono} style={{ fontSize: '0.76rem', color: ap?.bytel_paused ? '#fda4af' : 'var(--txt-2)' }}>{ap?.throttle || '—'}</span>
            </div>
            <QuotaRow used={ap?.quota_used} quota={ap?.quota_hour} notify={show} refresh={refreshAll} />
          </Card>
        </div>
      </div>

      {/* ================= PHASES ================= */}
      <div className={s.sectionTitle}>Phases · Collecte → Enrichissement → Vérification</div>
      <PhaseSummary ap={ap} />
      <ScopeCard ap={ap} notify={show} refresh={refreshAll} />

      {/* ================= FLUX ================= */}
      <div className={s.sectionTitle}>Flux en direct</div>
      <Card accent="cyan" glow={isRunning || !!healer?.running}>
        <CardHead
          icon={<IBolt />}
          title="Pipeline de synchronisation"
          sub="Bytel → Time Machine → Base → Healer → EPS enrichis"
          right={<Link href="/time-machine" className={cx(s.btn, s.btnSolid, s.accViolet)}><IClock /> Salle des moteurs</Link>}
        />
        <Pipeline stats={stats} healer={healer} periods={periods} />
      </Card>

      {/* ================= MATRIX ================= */}
      <div className={s.sectionTitle}>Couverture des périodes</div>
      <Card accent="emerald">
        <CardHead icon={<IGrid />} title="Matrice des périodes" sub="Cliquez un mois pour voir ce qui manque et le lancer seul" />
        <PeriodMatrix rows={periods} selected={selected} onSelect={p => setSelected(p === selected ? '' : p)} />
        {selRow && <PeriodPanel key={selRow.period} row={selRow} autopilotOn={!!ap?.enabled} busy={isRunning || !!healer?.running} notify={show} refresh={refreshAll} />}
      </Card>

      {/* ================= JOURNAL ================= */}
      <div className={s.sectionTitle}>Journal</div>
      <EventsTable periods={periodNames} period={selected} onPeriodClear={() => setSelected('')} storageKey="home" />

      <Maintenance periods={periodNames} isRunning={isRunning} currentOffset={stats?.period_offset || 0} notify={show} refresh={refreshAll} />

      <Toast msg={toast} />
    </Shell>
  );
}

/** Quota horaire de Bytel : ce qui est déjà consommé, et le maximum à ne pas dépasser. */
function QuotaRow({ used, quota, notify, refresh }: { used?: number; quota?: number; notify: (m: string) => void; refresh: () => void }) {
  const [draft, setDraft] = useState<string | null>(null);
  if (quota === undefined) return null;
  const save = async () => {
    const res = await setQuota(Number(draft));
    notify(res?.error ? `Quota inchangé : ${res.error}` : `Quota réglé à ${res.quota_hour} requêtes par heure.`);
    if (!res?.error) setDraft(null);
    refresh();
  };
  return (
    <div className={s.row} style={{ justifyContent: 'space-between', marginTop: 12, fontSize: '0.78rem', color: 'var(--txt-2)' }}>
      <label htmlFor="bytel-quota">Requêtes sur 1 h : <b className={s.mono}>{used ?? 0}</b> sur</label>
      <div className={s.row}>
        <input id="bytel-quota" type="number" min={20} max={20000} className={s.select} style={{ width: 96 }}
          value={draft ?? quota} onChange={e => setDraft(e.target.value)} />
        {draft !== null && Number(draft) !== quota && <button className={s.btn} style={{ padding: '6px 10px' }} onClick={save}>Enregistrer</button>}
      </div>
    </div>
  );
}
