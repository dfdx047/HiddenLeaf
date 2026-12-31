// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 DFD (dfdx047)
// Additional terms under GPLv3 Section 7(b) apply to DFD (dfdx047) contributions; see NOTICE.

// compat: what ARMSX2's SPU2 sources need of the rest of PCSX2. The IOP here is ps2xIOP (see ../hl_spu2.cpp).
#pragma once
#include "common/Pcsx2Types.h"
#include "common/Pcsx2Defs.h"
#include "common/Assertions.h"
static constexpr u32 PSXCLK = 36864000u;
struct HlPsxRegs { u32 cycle = 0; };
extern HlPsxRegs psxRegs;
