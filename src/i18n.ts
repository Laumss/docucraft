type Locale = 'zh' | 'zh-TW' | 'en' | 'ja';

export function localeFromHostLang(message: unknown): Locale {
  const data = message as {lang?: unknown; language?: unknown} | null;
  const value = typeof message === 'string' ? message : data?.lang ?? data?.language;
  if (typeof value !== 'string') {
    return 'en';
  }
  const [language, ...tags] = value.toLowerCase().split(/[-_]/);
  if (language === 'zh') {
    return tags.some(tag => ['hant', 'tw', 'hk', 'mo'].includes(tag)) ? 'zh-TW' : 'zh';
  }
  return language === 'ja' ? 'ja' : 'en';
}
