package io.github.najeegilani.voicetyping;

/** What the bubble writes: a language, the model file that has it, and for Urdu which letters. */
enum Lang {
    EN("en", "en", "en-ru-uk.tzf", "EN", R.string.lang_en, R.string.hold_en, R.string.free_en, R.string.finishing_en),
    UR("ur", "ur", "hi-mr-ur.tzf", "اردو", R.string.lang_ur, R.string.hold_ur, R.string.free_ur, R.string.finishing_ur),
    /**
     * Spoken Urdu or Hindi in Roman letters. The model has no such output; its Hindi one hears both, writes the short
     * vowels that Urdu script leaves out, and is turned into Roman letters by {@link Roman}.
     */
    ROMAN("roman", "hi", "hi-mr-ur.tzf", "Roman", R.string.lang_roman, R.string.hold_roman, R.string.free_roman, R.string.finishing_roman);

    /** id: for the settings; code: for the recognizer. */
    final String id, code, model, label;
    /** What the chip says to a screen reader, then what the caption says before the first words. */
    final int says, hold, free, finishing;

    Lang(String id, String code, String model, String label, int says, int hold, int free, int finishing) {
        this.id = id;
        this.code = code;
        this.model = model;
        this.label = label;
        this.says = says;
        this.hold = hold;
        this.free = free;
        this.finishing = finishing;
    }

    static Lang of(String id) {
        for (Lang l : values()) if (l.id.equals(id)) return l;
        return EN;
    }

    Lang next() { return values()[(ordinal() + 1) % values().length]; }
}
