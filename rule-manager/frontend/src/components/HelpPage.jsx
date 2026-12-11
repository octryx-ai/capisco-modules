import React from 'react';
import { ListOrdered, Eye, Sparkles, List, SlidersHorizontal, ShieldCheck } from 'lucide-react';

const SECTIONS = [
  {
    icon: ListOrdered,
    title: '1. Execution order, full trace & quick reordering',
    body: (
      <>
        <p style={{ margin: '0 0 8px' }}>
          Rules are evaluated strictly top-to-bottom (<span className="rm-mono">1..N</span>). All conditions inside a rule
          combine with <strong>AND</strong>. The first active, non-shadow rule that matches decides the output actions — while
          all remaining active rules are still evaluated so scores accumulate and every additional hit appears
          as <strong>SHADOWED</strong> in the trace.
        </p>
        <ul style={{ margin: 0, paddingLeft: 18, lineHeight: 1.6 }}>
          <li>Switch the left list between <strong>1..N</strong> (execution order) and <strong>Groups</strong> (collapsible folders).</li>
          <li>Click any position number (e.g. <span className="rm-mono">Pos 100</span> → type <span className="rm-mono">10</span> + <span className="rm-mono">Enter</span>) to jump instantly; use <strong>Undo order</strong> or <span className="rm-mono">Alt + ↑/↓</span> for quick adjustments.</li>
          <li>Use <strong>Move block</strong> (Bulk mode) or <strong>To pos</strong> (on a Group folder) to move multiple rules together.</li>
        </ul>
      </>
    )
  },
  {
    icon: Eye,
    title: '2. Shadow mode (observe only)',
    body: (
      <p style={{ margin: 0 }}>
        Enable <strong>Shadow</strong> on a rule to observe its match rate in the Single-Record Debugger, Replay, and Telemetry
        without applying its output actions or blocking subsequent rules. Once validated, switch it to active enforcement in one click.
      </p>
    )
  },
  {
    icon: Sparkles,
    title: '3. Wildcard syntax (* ? # \\)',
    body: (
      <>
        <p style={{ margin: '0 0 6px' }}>
          Wildcard text operators (<span className="rm-mono">matches wildcard</span>) and <strong>WILDCARD</strong> managed lists are case-insensitive and support:
        </p>
        <ul style={{ margin: 0, paddingLeft: 18, lineHeight: 1.6 }}>
          <li><span className="rm-mono">*</span> — zero or more characters (single line)</li>
          <li><span className="rm-mono">?</span> — exactly one character</li>
          <li><span className="rm-mono">#</span> — exactly one ASCII digit (<span className="rm-mono">0–9</span>)</li>
          <li><span className="rm-mono">\* \? \# \\</span> — escape literal wildcard characters</li>
        </ul>
      </>
    )
  },
  {
    icon: List,
    title: '4. Managed lists vs. inline values',
    body: (
      <p style={{ margin: 0 }}>
        Inline text conditions support up to <strong>256</strong> values. For larger sets or values shared across rules, use a
        central <strong>Managed Value List</strong> (<span className="rm-mono">EXACT</span>, <span className="rm-mono">IGNORE CASE</span>,
        or <span className="rm-mono">WILDCARD</span>). Directly inside any rule condition you can preview entries, click{' '}
        <strong>View / Edit</strong> to update the list with the live Pattern Tester, or click <strong>+ New list</strong> to create
        and link a fresh list without leaving the rule. Entries are newline-separated so commas stay intact.
      </p>
    )
  },
  {
    icon: SlidersHorizontal,
    title: '5. Templates, 2-layer curation & domain badges',
    body: (
      <p style={{ margin: 0 }}>
        Nothing in Rule Manager is domain-hardcoded. In <strong>Templates → Field catalogue</strong>, experts curate large raw schemas
        into clean tenant catalogues using <strong>Global</strong>, <strong>Restricted</strong>, <strong>Hidden</strong>, and{' '}
        <strong>Field packs</strong>. In <strong>Templates → Outputs &amp; actions</strong>, define your own{' '}
        <strong>Decision</strong> badges (technical value, label, colour meaning <span className="rm-mono">Pass / Check / Stop / Neutral</span>,
        and order) plus any additional <strong>Outputs</strong> and <strong>Hints</strong>.
      </p>
    )
  },
  {
    icon: ShieldCheck,
    title: '6. Safe rollout, quality & four-eyes governance',
    body: (
      <p style={{ margin: 0 }}>
        All edits happen in an isolated draft. Use <strong>Test &amp; simulate</strong> (Debugger, Replay, Telemetry &amp; Regression
        cases) and <strong>Quality</strong> (merge candidates, shadowed rules, Safe Clean Sweep) before publishing. Every release
        stores a change note, value-level diff, and full snapshot for 1-click <strong>Restore as draft</strong>. With four-eyes enabled,
        a second reviewer activates the release from <strong>History &amp; diff</strong> or <strong>Publications</strong>.
      </p>
    )
  }
];

export default function HelpPage() {
  return (
    <div className="rm-shell">
      <header className="rm-topbar" style={{ paddingBottom: 10 }}>
        <div className="rm-topbar__row">
          <span className="rm-crumb">Rule Manager /</span>
          <h1 className="rm-topbar__title">Guide</h1>
          <span className="rm-topbar__meta">
            Core semantics shared by Rule Manager and the canonical rule engine
          </span>
        </div>
      </header>

      <div className="rm-main">
        <div className="rm-grid rm-grid--2" style={{ gap: 12 }}>
          {SECTIONS.map(({ icon: Icon, title, body }) => (
            <section key={title} className="rm-panel">
              <div className="rm-panel__head">
                <Icon size={14} style={{ color: 'var(--cs-accent)' }} />
                <span className="rm-panel__title">{title}</span>
              </div>
              <div className="rm-panel__body" style={{ fontSize: 12.5, lineHeight: 1.55 }}>
                {body}
              </div>
            </section>
          ))}
        </div>
      </div>
    </div>
  );
}
