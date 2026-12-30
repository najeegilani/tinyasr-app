package io.github.najeegilani.voicetyping;

/** The two languages, each with the model file that has it. */
enum Lang {
    EN("en", "en-ru-uk.tzf", "EN", R.string.hold_en, R.string.free_en, R.string.finishing_en),
    UR("ur", "hi-mr-ur.tzf", "اردو", R.string.hold_ur, R.string.free_ur, R.string.finishing_ur);

    final String code, model, label;
    /** What the caption says before the first words. */
    final int hold, free, finishing;

    Lang(String code, String model, String label, int hold, int free, int finishing) {
        this.code = code;
        this.model = model;
        this.label = label;
        this.hold = hold;
        this.free = free;
        this.finishing = finishing;
    }

    static Lang of(String code) { return UR.code.equals(code) ? UR : EN; }

    Lang other() { return this == EN ? UR : EN; }
}
