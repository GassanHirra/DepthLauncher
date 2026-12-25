package io.github.gassanhirra.depthlauncher;

import java.util.regex.Pattern;

/**
 * "Hide nudity": decides from a work's title, the museum's subject tags and its description text
 * whether it is likely to show nude figures. The museums tag nudes ("nudes", "female nudes") and
 * describe them ("a nude model"); classical subjects that are almost always painted nude (Venus,
 * bathers, nymphs, Leda, odalisques...) are caught by title. It errs on the side of hiding.
 * It reads text, not the picture, so an untagged and undescribed work can still get through.
 */
final class Modesty {
    private Modesty() { }

    private static final Pattern WORDS = Pattern.compile("\\b("
            + "nudes?|nudity|naked|naakte?|undress(ed|ing)?|unclothed|disrobed?|bare[- ]breasted|topless|breasts?|torso"
            + "|baths?|bathers?|bathing|bathsheba|toilette|odalisques?|loincloth|shirtless|bare[- ]chested|tahiti\\w*"
            + "|venus|aphrodite|nymphs?|naiads?|nereids?|leda|dana[eë]|susanna|satyrs?|fauns?|bacchanal(ia|e)?|bacchantes?|bacchus"
            + "|three graces|judg(e)?ment of paris|andromeda|adam and eve|mermaids?|sirens?|psyche|cupid|amor|galatea"
            + "|diana|actaeon|europa|lucretia|cleopatra|sebastian|putti|putto|the fall of man|garden of eden"
            + ")\\b", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    static boolean likely(String... texts) {
        for (String t : texts) if (t != null && !t.isEmpty() && WORDS.matcher(t).find()) return true;
        return false;
    }
}
