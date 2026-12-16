package app.era.android

/** The scan sheet's one decision (final review #3): Save or Discard happens once, and leaving without saving drops the scan. */
class SheetGate {
    private var decided = false
    private var saved = false

    @Synchronized fun save(): Boolean { if (decided) return false; decided = true; saved = true; return true }
    @Synchronized fun discard(): Boolean { if (decided) return false; decided = true; return true }
    /** True when leaving the sheet should drop the pending scan (nothing was saved). */
    @Synchronized fun leave(): Boolean { if (saved) return false; decided = true; return true }
}
