// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 DFD (dfdx047)
// Additional terms under GPLv3 Section 7(b) apply to DFD (dfdx047) contributions; see NOTICE.

// compat: the one setting the mixer reads
#pragma once
#include "R3000A.h"
struct HlEmuConfig { struct { bool LightweightMode = false; } SPU2; };
extern HlEmuConfig EmuConfig;
