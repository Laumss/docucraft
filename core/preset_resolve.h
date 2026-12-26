// core/preset_resolve.h
//
// Core-side reading-preset expansion. Historically the preset table
// (include/docucraft/presets.h) was expanded only by the desktop CLI
// (cli/main.cpp parseArgs), so the ink_convert/JSON path — the one Android
// uses — silently ignored presets: all four rendered with Options' hardcoded
// defaults. This module moves the expansion behind parseOptions so every
// frontend gets identical behavior.
//
// Design: sentinels live ONLY in OptionOverrides, which exists during option
// parsing and is destroyed afterwards. Options keeps its concrete defaults
// and layout code never sees a negative value (layout reads margins unguarded).

#ifndef DOCUCRAFT_PRESET_RESOLVE_H
#define DOCUCRAFT_PRESET_RESOLVE_H

#include <string>

#include "options.h"

namespace docucraft {

// Parse-stage only. -1 == "caller did not specify; preset (or Options
// default) decides". Consumed by resolvePresetOverrides and NEVER stored
// into Options.
struct OptionOverrides {
    // Frontend/wire unit. Legacy *Px fields keep older callers readable while
    // every current surface sends the page-relative u values.
    double marginTopU = -1.0, marginRightU = -1.0;
    double marginBottomU = -1.0, marginLeftU = -1.0;
    int    marginTopPx = -1, marginRightPx = -1;
    int    marginBottomPx = -1, marginLeftPx = -1;
    double lineHeightMul        = -1.0;
    double paragraphSpacingPx   = -1.0;   // PX (wire unit); the preset table is em
    double firstLineIndentChars = -1.0;
};

// Applies io->preset (if non-empty and known) to *io, with `ov` as the
// "explicit caller value wins" mask. Postconditions:
//   * every touched field is >= 0 and concrete
//   * io->preset is left INTACT (the text pipeline selects TxtMode from it)
//   * io->paragraphSpacing is in PIXELS
// Returns false only for an unknown non-empty preset name; an empty preset
// is a no-op success.
bool resolvePresetOverrides(const OptionOverrides& ov, Options* io,
                            std::string* errMsg);

}  // namespace docucraft

#endif  // DOCUCRAFT_PRESET_RESOLVE_H
