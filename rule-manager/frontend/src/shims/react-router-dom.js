const React = window.React;

export const ModuleRouterContext = React.createContext({
  path: '/rule-manager',
  params: {},
  navigate: () => {}
});

export const useNavigate = () => React.useContext(ModuleRouterContext).navigate;
export const useParams = () => React.useContext(ModuleRouterContext).params;
export const useLocation = () => ({ pathname: React.useContext(ModuleRouterContext).path });

export const Link = ({ to, children, className, style, onClick }) => {
  const { navigate } = React.useContext(ModuleRouterContext);
  return React.createElement('a', {
    href: to,
    className,
    style,
    onClick: (e) => {
      e.preventDefault();
      onClick?.(e);
      navigate(to);
    }
  }, children);
};
