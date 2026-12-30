package io.github.najeegilani.voicetyping;

/** The two languages, each with the model file that has it. */
enum Lang {
    EN("en", "en-ru-uk.tzf", "English", ",", ".", "?"),
    UR("ur", "hi-mr-ur.tzf", "اردو", "،", "۔", "؟");

    final String code, model, label, comma, stop, question;

    Lang(String code, String model, String label, String comma, String stop, String question) {
        this.code = code;
        this.model = model;
        this.label = label;
        this.comma = comma;
        this.stop = stop;
        this.question = question;
    }

    static Lang of(String code) {
        return UR.code.equals(code) ? UR : EN;
    }
}
