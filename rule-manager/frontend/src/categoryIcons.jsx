import React from 'react';
import {
  Hash, Type, List, Globe, Gauge, Tag, Shield, Layers, Sliders, FileText
} from 'lucide-react';

/**
 * Strips leading emoji from imported field labels and returns a clean generic Lucide icon
 * based purely on variable valueType and category keywords (zero domain hardcoding).
 */
export const stripEmoji = (label) => String(label ?? '').replace(/^[\p{Emoji_Presentation}\p{Extended_Pictographic}\s]+/u, '').trim() || String(label ?? '');

export function FieldIcon({ variable, size = 14 }) {
  const vt = String(variable?.valueType || variable?.type || '').toUpperCase();
  const cat = String(variable?.category || '').toLowerCase();
  const props = { size, style: { flexShrink: 0, color: 'var(--rm-muted)' } };

  if (vt === 'NUMBER') return <Gauge {...props} />;
  if (vt === 'LIST') return <List {...props} />;
  if (vt === 'OPTION') return <Sliders {...props} />;
  if (cat.includes('geo') || cat.includes('loc') || cat.includes('region')) return <Globe {...props} />;
  if (cat.includes('risk') || cat.includes('sec') || cat.includes('dec')) return <Shield {...props} />;
  if (cat.includes('tag') || cat.includes('cat') || cat.includes('group')) return <Tag {...props} />;
  if (cat.includes('id') || cat.includes('num')) return <Hash {...props} />;
  if (cat.includes('sys') || cat.includes('meta')) return <Layers {...props} />;
  if (vt === 'TEXT') return <Type {...props} />;
  return <FileText {...props} />;
}
