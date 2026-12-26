#pragma once

namespace desktop {
enum class UiLang { En, Zh };

inline UiLang& uiLangState() {
    static UiLang current = UiLang::Zh;
    return current;
}

inline UiLang uiLang() { return uiLangState(); }
inline void setUiLang(UiLang lang) { uiLangState() = lang; }
inline const char* tr(const char* en, const char* zh) {
    return uiLangState() == UiLang::Zh ? zh : en;
}
}  // namespace desktop
