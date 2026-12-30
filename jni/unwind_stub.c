// tinyasr is built with panic=abort, so nothing ever unwinds. Rust's prebuilt std still refers to the unwinder; these
// answer "no frames", which makes a panic abort directly.
typedef int code;
code _Unwind_RaiseException(void *e) { return 5; /* _URC_END_OF_STACK */ }
void _Unwind_Resume(void *e) { __builtin_trap(); }
void _Unwind_DeleteException(void *e) {}
code _Unwind_Backtrace(void *fn, void *arg) { return 5; }
unsigned long _Unwind_GetIP(void *c) { return 0; }
unsigned long _Unwind_GetIPInfo(void *c, int *b) { if (b) *b = 0; return 0; }
unsigned long _Unwind_GetCFA(void *c) { return 0; }
unsigned long _Unwind_GetRegionStart(void *c) { return 0; }
unsigned long _Unwind_GetTextRelBase(void *c) { return 0; }
unsigned long _Unwind_GetDataRelBase(void *c) { return 0; }
void *_Unwind_GetLanguageSpecificData(void *c) { return 0; }
void *_Unwind_FindEnclosingFunction(void *p) { return 0; }
void _Unwind_SetGR(void *c, int i, unsigned long v) {}
void _Unwind_SetIP(void *c, unsigned long v) {}
void *__dso_handle __attribute__((visibility("hidden"))) = &__dso_handle;
