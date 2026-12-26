// PP-OCRv5 mobile models embedded in the library. DOCUCRAFT_PPOCR_DIR is set
// by CMake to third_party/ppocr. Each .param gets a terminating NUL for
// ncnn::Net::load_param_mem; each .bin stays 16-byte aligned for load_model.
// The plugin host extracts native libraries into a noexec directory and
// offers no asset path to the core, so the models travel inside the .so.

#if defined(_WIN32)
#define HC_RODATA ".section .rdata,\"dr\"\n"
#define HC_HIDDEN(sym) ""
#elif defined(__APPLE__)
#define HC_RODATA ".const_data\n"
#define HC_HIDDEN(sym) ".private_extern " #sym "\n"
#else
#define HC_RODATA ".section .rodata\n"
// Keep the symbols out of libdocucraft_jni.so's dynamic symbol table.
#define HC_HIDDEN(sym) ".hidden " #sym "\n"
#endif

#define HC_EMBED(sym, file, nul)                                   \
    __asm__(HC_RODATA                                              \
            ".balign 16\n"                                         \
            ".globl " #sym "\n"                                    \
            HC_HIDDEN(sym)                                         \
            #sym ":\n"                                             \
            ".incbin \"" DOCUCRAFT_PPOCR_DIR "/" file "\"\n"        \
            nul                                                    \
            ".globl " #sym "_end\n"                                \
            HC_HIDDEN(sym##_end)                                   \
            #sym "_end:\n"                                         \
            ".byte 0\n"                                            \
            ".text\n");

HC_EMBED(hc_ppocr_det_param, "PP_OCRv5_mobile_det.ncnn.param", ".byte 0\n")
HC_EMBED(hc_ppocr_det_bin,   "PP_OCRv5_mobile_det.ncnn.bin",   "")
HC_EMBED(hc_ppocr_rec_param, "PP_OCRv5_mobile_rec.ncnn.param", ".byte 0\n")
HC_EMBED(hc_ppocr_rec_bin,   "PP_OCRv5_mobile_rec.ncnn.bin",   "")
