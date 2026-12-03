#pragma once

#include <functional>

bool open_window(bool fullscreen);
int run_window(const std::function<int()> &emulate);
// The speed of the last second, for a host that shows it itself: emulated frames a second (60 is full speed), pictures presented a
// second, CPU and GPU busy in percent, then per second what ran in the slow interpreters: EE instructions and VU1 programs the
// build does not have. Any thread.
void speed_now(float out[6]);
// reads SDL's events, the keyboard and the game controllers into the console's two controller ports (once a frame in a window
// run); host/pad_test.cpp calls it without a window
void poll_input();
