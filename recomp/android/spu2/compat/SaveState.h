// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 DFD (dfdx047)
// Additional terms under GPLv3 Section 7(b) apply to DFD (dfdx047) contributions; see NOTICE.

// compat: no savestates here
#pragma once
#include "common/Pcsx2Types.h"
enum class FreezeAction { Load, Save, Size };
struct freezeData { int size; u8 *data; };
