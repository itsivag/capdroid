// In place of libtracing_perfetto's header, which hwui's Bitmap.cpp includes after Perfetto's own: nothing is traced here.
#pragma once
#undef PERFETTO_TE
#define PERFETTO_TE(...) ((void)0)
