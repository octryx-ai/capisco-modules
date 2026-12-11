import './styles.css';
import RuleSetsPage from './components/RuleSetsPage';
import RuleSetWorkspacePage from './components/RuleSetWorkspacePage';
import TemplatesPage from './components/TemplatesPage';
import ListsPage from './components/ListsPage';
import PublicationsPage from './components/PublicationsPage';
import HelpPage from './components/HelpPage';

const React = window.React;
const BASE = '/rule-manager';

const resolve = (path) => {
  const clean = (path.startsWith(BASE) ? path.slice(BASE.length) : path).split('?')[0];
  const parts = clean.split('/').filter(Boolean);

  if (parts[0] === 'rule-sets' && parts[1]) {
    return { View: RuleSetWorkspacePage, props: { ruleSetId: parts[1] } };
  }
  if (parts[0] === 'templates') return { View: TemplatesPage, props: {} };
  if (parts[0] === 'lists') return { View: ListsPage, props: {} };
  if (parts[0] === 'publications') return { View: PublicationsPage, props: {} };
  if (parts[0] === 'help') return { View: HelpPage, props: {} };
  return { View: RuleSetsPage, props: {} };
};

const ModuleRoot = ({ initialPath, hostNavigate, registerSetPath }) => {
  const [path, setPath] = React.useState(initialPath || BASE);

  React.useEffect(() => {
    registerSetPath(setPath);
  }, [registerSetPath]);

  const navigate = React.useCallback((target) => {
    const abs = typeof target === 'string'
      ? (target.startsWith('/') ? target : `${BASE}/${target}`)
      : BASE;
    setPath(abs);
    hostNavigate(abs);
  }, [hostNavigate]);

  const { View, props } = resolve(path);
  return <View {...props} navigate={navigate} />;
};

const roots = new Map();

(window.Capisco || window.AppCenter)?.registerModule({
  id: 'rule-manager',
  mount(container, context) {
    const root = window.ReactDOMClient.createRoot(container);
    let setPathRef = null;
    roots.set(container, { root });
    root.render(
      <ModuleRoot
        initialPath={context?.path || BASE}
        hostNavigate={context?.navigate || (() => {})}
        registerSetPath={(fn) => { setPathRef = fn; }}
      />
    );
    return { setPath: (p) => setPathRef && setPathRef(p) };
  },
  unmount(container) {
    const entry = roots.get(container);
    if (entry) {
      entry.root.unmount();
      roots.delete(container);
    }
  }
});
