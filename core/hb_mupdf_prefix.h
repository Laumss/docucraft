// hb_mupdf_prefix.h — force-included into every docucraft_core TU when
// DOCUCRAFT_HB_MUPDF=1 (i.e. DOCUCRAFT_TEXT_MODE + DOCUCRAFT_PDFIN, see
// cpp/CMakeLists.txt).
//
// MuPDF's libmupdf-third.a embeds a complete HarfBuzz whose PUBLIC symbols
// are renamed hb_* -> fzhb_* (MuPDF builds it that way deliberately, and
// additionally overrides the hb allocator with fz_hb_malloc/free). Its
// INTERNAL cross-object symbols (hb_ot_*, _hb_*) are NOT renamed, so linking
// our own FetchContent HarfBuzz alongside silently interleaves the two
// copies and crashes inside hb_ot_shape (SIGSEGV on CJK shaping in the EPUB
// engine). The fix: don't ship a second HarfBuzz at all — call MuPDF's copy.
//
// Every hb_* function docucraft uses is macro-remapped to its fzhb_* twin
// below. The macros must be defined before any <hb.h>/<hb-ft.h> include,
// which is why this header is force-included (-include) rather than included
// by hand. When DOCUCRAFT_HB_MUPDF is not set this header is a no-op.
#pragma once

#ifdef DOCUCRAFT_HB_MUPDF

#define hb_buffer_create                    fzhb_buffer_create
#define hb_buffer_destroy                   fzhb_buffer_destroy
#define hb_buffer_add_utf8                  fzhb_buffer_add_utf8
#define hb_buffer_set_direction             fzhb_buffer_set_direction
#define hb_buffer_guess_segment_properties  fzhb_buffer_guess_segment_properties
#define hb_buffer_get_glyph_infos           fzhb_buffer_get_glyph_infos
#define hb_buffer_get_glyph_positions       fzhb_buffer_get_glyph_positions
#define hb_shape                            fzhb_shape
#define hb_feature_from_string              fzhb_feature_from_string
#define hb_ft_font_create_referenced        fzhb_ft_font_create_referenced
#define hb_ft_font_set_funcs                fzhb_ft_font_set_funcs
#define hb_font_destroy                     fzhb_font_destroy

#endif // DOCUCRAFT_HB_MUPDF
