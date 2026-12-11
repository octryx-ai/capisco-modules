const React = window.React;

export const useTranslation = () => {
  const i18n = typeof window !== 'undefined' ? window.i18next : null;
  const [, redraw] = React.useState(0);

  React.useEffect(() => {
    if (!i18n || !i18n.on) return undefined;
    const onChange = () => redraw((n) => n + 1);
    i18n.on('languageChanged', onChange);
    i18n.on('loaded', onChange);
    return () => {
      i18n.off?.('languageChanged', onChange);
      i18n.off?.('loaded', onChange);
    };
  }, [i18n]);

  const t = React.useCallback((key, fallbackOrOpts) => {
    if (i18n && typeof i18n.t === 'function') {
      return i18n.t(key, fallbackOrOpts);
    }
    if (typeof fallbackOrOpts === 'string') return fallbackOrOpts;
    if (fallbackOrOpts && typeof fallbackOrOpts.defaultValue === 'string') {
      return fallbackOrOpts.defaultValue;
    }
    return key;
  }, [i18n]);

  return { t, i18n };
};
