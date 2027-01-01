// A finished frame that goes from OpenGL to the screen without being copied: window.cpp has ANGLE draw into memory that the
// processor can read as well, and the window's layer shows that memory. Plain C types only, as ANGLE's side knows nothing of Android's.
#pragma once

struct CapdroidFrame {
    const void* pixels;  // RGBA, 8 bits each, colours multiplied by alpha
    int width, height, rowBytes;
    bool bottomUp;  // the first row is the lowest one, as in OpenGL
    // Called once with `owner`, on any thread, when nobody looks at the pixels any longer. Only if the window has taken the frame.
    void (*done)(void* owner);
    void* owner;
    bool taken;  // the window's answer. Windows that do not know this operation leave it as it is
};

// An operation of ANativeWindow::perform(), with a CapdroidFrame*: shows that frame as the next one.
#define CAPDROID_WINDOW_SHOW 1001
