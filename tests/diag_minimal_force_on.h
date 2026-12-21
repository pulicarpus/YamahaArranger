#pragma once
// DIAGNOSTICS_MINIMAL G4 shim (test-only, force-included with -include): the whole test binary runs with the native gates ON,
// so an unchanged existing test (e.g. tests/pb1a_kit_change_test.cpp) proves its behaviour does not depend on the gated work.
#include "diag_minimal.h"
namespace diag_minimal_force_on { inline const bool applied = (diag_minimal::set(true), true); }
