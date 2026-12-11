import React from 'react';
import { Upload, Trash2, ShieldCheck } from 'lucide-react';
import { api } from '../api';
import RulesTab from './RulesTab';
import TestSimulateWorkbench from './TestSimulateWorkbench';
import ListsPage from './ListsPage';
import HistoryDiffTab from './HistoryDiffTab';
import QualityPanel from './QualityPanel';
import PublishGateModal from './PublishGateModal';

export default function RuleSetWorkspacePage({ ruleSetId, navigate }) {
  const initialTab = React.useMemo(() => {
    try {
      const t = new URLSearchParams(window.location.search).get('tab');
      return t && ['rules', 'test', 'lists', 'quality', 'history'].includes(t) ? t : 'rules';
    } catch {
      return 'rules';
    }
  }, [ruleSetId]);
  const [workspace, setWorkspace] = React.useState(null);
  const [tab, setTab] = React.useState(initialTab);
  React.useEffect(() => { setTab(initialTab); }, [initialTab]);
  const [publishModalOpen, setPublishModalOpen] = React.useState(false);
  const [loading, setLoading] = React.useState(true);
  const [busy, setBusy] = React.useState(false);
  const [error, setError] = React.useState(null);
  const [notice, setNotice] = React.useState(null);

  const load = React.useCallback(async () => {
    setError(null);
    try {
      const ws = await api.get(`/rule-sets/${ruleSetId}`);
      setWorkspace(ws);
    } catch (e) {
      setError(e.message);
    } finally {
      setLoading(false);
    }
  }, [ruleSetId]);

  React.useEffect(() => { load(); }, [load]);

  const ensureDraft = async () => {
    setBusy(true);
    setError(null);
    try {
      await api.post(`/rule-sets/${ruleSetId}/draft`);
      await load();
    } catch (e) {
      setError(e.message);
    } finally {
      setBusy(false);
    }
  };

  const discardDraft = async () => {
    if (!window.confirm('Discard all unsaved draft changes?')) return;
    setBusy(true);
    try {
      await api.del(`/rule-sets/${ruleSetId}/draft`);
      setNotice('Draft discarded.');
      await load();
    } catch (e) {
      setError(e.message);
    } finally {
      setBusy(false);
    }
  };

  if (loading) return <div className="rm-page"><div className="rm-body">Loading rule set…</div></div>;
  if (!workspace) return <div className="rm-page"><div className="rm-body"><div className="rm-alert rm-alert--error">{error || 'Rule set not found.'}</div></div></div>;

  const ruleCount = workspace.draft ? (workspace.draft.rules?.length || 0) : (workspace.activeRuleCount || 0);

  return (
    <div className="rm-page">
      {/* Flush Foundry Top Header + Attached Underline Tabs */}
      <header className="rm-topbar">
        <div className="rm-topbar-row">
          <span className="rm-breadcrumb">
            <button type="button" onClick={() => navigate('/rule-manager/rule-sets')}>Rule Manager</button>
            <span>/</span>
            <button type="button" onClick={() => navigate('/rule-manager/rule-sets')}>Rule sets</button>
            <span>/</span>
            <span>{workspace.tenantName}</span>
            <span>/</span>
          </span>
          <h1 className="rm-topbar-title">{workspace.name}</h1>
          {workspace.draft ? (
            <span className="rm-badge rm-badge--warn">DRAFT v{workspace.draft.version}</span>
          ) : workspace.activeVersion ? (
            <span className="rm-badge rm-badge--ok">ACTIVATED v{workspace.activeVersion}</span>
          ) : (
            <span className="rm-badge">NOT ACTIVE</span>
          )}
          {workspace.fourEyes && <span className="rm-badge rm-badge--accent"><ShieldCheck size={11} /> Four-eyes</span>}
          <span className="rm-topbar-meta" style={{ minWidth: 0, flex: '0 1 auto' }}>
            {ruleCount} rules · first match decides · all rules traced
          </span>

          <div style={{ flex: '1 1 auto' }} />

          <div className="rm-actions">
            <button type="button" className="rm-btn" onClick={() => setTab('test')}>
              Test {workspace.draft ? 'draft' : 'active'}
            </button>
            {!workspace.draft ? (
              <button type="button" className="rm-btn rm-btn--primary" disabled={busy} onClick={ensureDraft}>
                Edit as draft
              </button>
            ) : (
              <>
                <button type="button" className="rm-btn rm-btn--danger" disabled={busy} onClick={discardDraft}>
                  <Trash2 size={13} /> Discard draft
                </button>
                <button type="button" className="rm-btn rm-btn--primary" disabled={busy} onClick={() => setPublishModalOpen(true)}>
                  <Upload size={13} /> {workspace.fourEyes ? 'Publish for review' : 'Publish & activate'}
                </button>
              </>
            )}
          </div>
        </div>

        <nav className="rm-tabs" aria-label="Rule set sections">
          <button type="button" className={`rm-tab ${tab === 'rules' ? 'rm-tab--active' : ''}`} onClick={() => setTab('rules')}>
            Rules ({ruleCount})
          </button>
          <button type="button" className={`rm-tab ${tab === 'test' ? 'rm-tab--active' : ''}`} onClick={() => setTab('test')}>
            Test &amp; simulate
          </button>
          <button type="button" className={`rm-tab ${tab === 'lists' ? 'rm-tab--active' : ''}`} onClick={() => setTab('lists')}>
            Lists ({(workspace.lists || []).length})
          </button>
          <button type="button" className={`rm-tab ${tab === 'quality' ? 'rm-tab--active' : ''}`} onClick={() => setTab('quality')}>
            Quality
          </button>
          <button type="button" className={`rm-tab ${tab === 'history' ? 'rm-tab--active' : ''}`} onClick={() => setTab('history')}>
            History &amp; diff{workspace.pendingReviewCount > 0 ? ` (${workspace.pendingReviewCount})` : ''}
          </button>
        </nav>
      </header>

      <div className="rm-body">
        {error && <div className="rm-alert rm-alert--error">{error}</div>}
        {notice && <div className="rm-alert rm-alert--ok">{notice}</div>}
        {workspace.pendingReviewCount > 0 && tab !== 'history' && (
          <div className="rm-alert rm-alert--warn" style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
            <span>{workspace.pendingReviewCount} publication(s) waiting for four-eyes approval.</span>
            <button type="button" className="rm-btn rm-btn--sm" onClick={() => setTab('history')}>Review now</button>
          </div>
        )}

        {tab === 'rules' && (
          <RulesTab
            workspace={workspace}
            onReload={load}
            onJumpToTest={() => setTab('test')}
            onOpenTemplateOutputs={() => navigate(`/rule-manager/templates?templateId=${workspace.templateId}&tab=outputs`)}
          />
        )}

        {tab === 'test' && (
          <TestSimulateWorkbench workspace={workspace} onReload={load} />
        )}

        {tab === 'lists' && (
          <ListsPage embeddedTenantId={workspace.tenantId} onListsChanged={load} />
        )}

        {tab === 'quality' && (
          <QualityPanel workspace={workspace} onReload={load} onOpenRule={() => setTab('rules')} />
        )}

        {tab === 'history' && (
          <HistoryDiffTab workspace={workspace} onReload={load} />
        )}
      </div>

      {publishModalOpen && (
        <PublishGateModal
          ruleSetId={ruleSetId}
          fourEyes={Boolean(workspace.fourEyes)}
          onClose={() => setPublishModalOpen(false)}
          onPublished={async () => {
            setNotice(workspace.fourEyes
              ? 'Published — waiting for four-eyes approval in History & diff.'
              : 'Published and activated.');
            await load();
            if (workspace.fourEyes) setTab('history');
          }}
        />
      )}
    </div>
  );
}
