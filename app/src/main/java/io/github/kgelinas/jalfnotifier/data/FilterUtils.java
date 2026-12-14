package io.github.kgelinas.jalfnotifier.data;
import io.github.kgelinas.jalfnotifier.ui.*;
import io.github.kgelinas.jalfnotifier.data.*;
import io.github.kgelinas.jalfnotifier.data.repository.*;
import io.github.kgelinas.jalfnotifier.worker.*;
import io.github.kgelinas.jalfnotifier.util.*;


import java.util.Collection;
import java.util.List;

/**
 * Pure, stateless utility class for filtering lists of chat, event, and
 * favorites items.
 * All methods are free of side-effects (no UI, no Context), making them fully
 * testable
 * on the JVM without an Android emulator.
 */
public class FilterUtils {

    private FilterUtils() {
        // Utility class - do not instantiate
    }

    // ==============================================================
    // Sex Icon Matching
    // ==============================================================

    /**
     * Checks whether a given sex icon URL matches any of the provided gender label
     * filters.
     *
     * <p>
     * JALF sex icon URLs contain a numeric gender code embedded in the path, e.g.
     * {@code /images/ic_sex_1_xxx.png} for "Homme" (male). This method maps the
     * following
     * canonical labels to their corresponding codes:
     * </p>
     *
     * <ul>
     * <li>Homme → code 1</li>
     * <li>Femme → code 2</li>
     * <li>Couple → code 4</li>
     * <li>Travesti → code 8</li>
     * <li>Trans → code 16</li>
     * <li>Couple F → code 32</li>
     * <li>Couple H → code 64</li>
     * </ul>
     *
     * @param sexIconUrl   the sex icon URL from the chat/event/favorite item; may
     *                     be null or empty
     * @param activeLabels the set of currently active gender filter labels
     * @return true if the URL matches at least one label's pattern, false otherwise
     */
    public static boolean matchesAnySex(String sexIconUrl, Collection<String> activeLabels) {
        if (sexIconUrl == null || sexIconUrl.isEmpty())
            return false;
        for (String label : activeLabels) {
            switch (label) {
                case "Homme":
                case "Male":
                    if (sexIconUrl.contains("_sex_1_") || sexIconUrl.endsWith("/1"))
                        return true;
                    break;
                case "Femme":
                case "Female":
                    if (sexIconUrl.contains("_sex_2_") || sexIconUrl.endsWith("/2"))
                        return true;
                    break;
                case "Couple":
                    if (sexIconUrl.contains("_sex_4_") || sexIconUrl.endsWith("/4"))
                        return true;
                    break;
                case "Travesti":
                    if (sexIconUrl.contains("_sex_8_") || sexIconUrl.endsWith("/8"))
                        return true;
                    break;
                case "Trans":
                    if (sexIconUrl.contains("_sex_16_") || sexIconUrl.endsWith("/16"))
                        return true;
                    break;
                case "Couple F":
                    if (sexIconUrl.contains("_sex_32_") || sexIconUrl.endsWith("/32"))
                        return true;
                    break;
                case "Couple H":
                    if (sexIconUrl.contains("_sex_64_") || sexIconUrl.endsWith("/64"))
                        return true;
                    break;
            }
        }
        return false;
    }

    // ==============================================================
    // Chat Item Filtering
    // ==============================================================

    public static final int FILTER_STATUS_ALL = 0;
    public static final int FILTER_STATUS_READ = 1;
    public static final int FILTER_STATUS_UNREAD = 2;
    public static final int FILTER_STATUS_DELIVERED = 3;
    public static final int FILTER_STATUS_RECEIVED = 4;

    public static final int FILTER_LAST_LOGIN_ALL = 0;
    public static final int FILTER_LAST_LOGIN_DAY = 1;
    public static final int FILTER_LAST_LOGIN_WEEK = 2;
    public static final int FILTER_LAST_LOGIN_MONTH = 3;

    private static final long ONE_HOUR_MS = 60L * 60L * 1000L;
    private static final long ONE_DAY_MS = 24L * ONE_HOUR_MS;
    private static final long ONE_WEEK_MS = 7L * ONE_DAY_MS;
    private static final long ONE_MONTH_MS = 30L * ONE_DAY_MS;

    /**
     * Parses a JALF last_connection string (French or English) into an approximate
     * epoch timestamp in milliseconds, relative to {@code now}.
     *
     * @param value    the raw last_connection string (e.g., "ce soir", "Il y a 2 jours", "need_vip")
     * @param isOnline true if the user is currently online
     * @param now      current timestamp in milliseconds
     * @return approximate epoch timestamp in ms, or 0 if unknown / unavailable
     */
    public static long parseLastConnectionToTimestamp(String value, boolean isOnline, long now) {
        if (isOnline) {
            return now;
        }
        if (value == null || value.trim().isEmpty() || value.equalsIgnoreCase("need_vip")) {
            return 0;
        }

        String str = value.trim().toLowerCase(java.util.Locale.ROOT);

        // Handle precise French connection states in order of modern/scraped presence
        if (str.contains("présentement en ligne") || str.equals("membre présentement en ligne")) {
            return now;
        }
        if (str.contains("en ligne") || str.contains("online") || str.contains("maintenant")
                || str.contains("now") || str.contains("en ce moment") || str.contains("à l'instant")) {
            return now;
        }
        if (str.contains("quelques secondes") || str.contains("moins d'une minute")) {
            return now - 30_000L;
        }
        if (str.equals("ce soir")) {
            return now - 2L * ONE_HOUR_MS;
        }
        if (str.equals("cet après-midi") || str.equals("cet apres-midi")) {
            return now - 6L * ONE_HOUR_MS;
        }
        if (str.equals("ce matin") || str.equals("aujourd'hui") || str.equals("aujourdhui") || str.equals("today")) {
            return now - 12L * ONE_HOUR_MS;
        }
        if (str.equals("cette nuit")) {
            return now - 18L * ONE_HOUR_MS;
        }
        if (str.equals("hier soir")) {
            return now - 24L * ONE_HOUR_MS;
        }
        if (str.equals("la nuit passée") || str.equals("la nuit passee")) {
            return now - 26L * ONE_HOUR_MS;
        }
        if (str.equals("hier après-midi") || str.equals("hier apres-midi")) {
            return now - 30L * ONE_HOUR_MS;
        }
        if (str.equals("hier matin")) {
            return now - 36L * ONE_HOUR_MS;
        }
        if (str.equals("hier") || str.equals("yesterday")) {
            return now - 30L * ONE_HOUR_MS;
        }

        // Relative time like "Il y a une semaine", "Il y a un mois", "Il y a 3 jours", "5 minutes ago"
        if (str.contains("il y a") || str.contains("ago") || str.contains("plus d'")) {
            if (str.contains("une minute") || str.contains("a minute")) {
                return now - 60_000L;
            }
            if (str.contains("une heure") || str.contains("an hour")) {
                return now - ONE_HOUR_MS;
            }
            if (str.contains("un jour") || str.contains("a day")) {
                return now - ONE_DAY_MS;
            }
            if (str.contains("plus d'une semaine")) {
                return now - 10L * ONE_DAY_MS;
            }
            if (str.contains("une semaine") || str.contains("a week")) {
                return now - ONE_WEEK_MS;
            }
            if (str.contains("plus d'un ans") || str.contains("plus d'un an")) {
                return now - 500L * ONE_DAY_MS;
            }
            if (str.contains("un an") || str.contains("a year")) {
                return now - 365L * ONE_DAY_MS;
            }
            if (str.contains("plus d'un mois")) {
                return now - 45L * ONE_DAY_MS;
            }
            if (str.contains("un mois") || str.contains("a month")) {
                return now - ONE_MONTH_MS;
            }

            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\d+").matcher(str);
            if (m.find()) {
                int val = Integer.parseInt(m.group());
                if (str.contains("minute")) {
                    return now - val * 60_000L;
                } else if (str.contains("heure") || str.contains("hour")) {
                    return now - val * ONE_HOUR_MS;
                } else if (str.contains("jour") || str.contains("day")) {
                    return now - val * ONE_DAY_MS;
                } else if (str.contains("semaine") || str.contains("week")) {
                    return now - val * ONE_WEEK_MS;
                } else if (str.contains("mois") || str.contains("month")) {
                    return now - val * ONE_MONTH_MS;
                } else if (str.contains("ans") || str.contains("an") || str.contains("year")) {
                    return now - val * 365L * ONE_DAY_MS;
                }
            }
        }

        return 0;
    }

    /**
     * Checks whether a user's last connection matches the selected last-login filter.
     */
    public static boolean matchesLastLoginFilter(String lastConnection, boolean isOnline,
            int lastLoginFilter, long now) {
        if (lastLoginFilter == FILTER_LAST_LOGIN_ALL) {
            return true;
        }
        long ts = parseLastConnectionToTimestamp(lastConnection, isOnline, now);
        if (ts <= 0) {
            return false;
        }
        long ageMs = now - ts;
        if (lastLoginFilter == FILTER_LAST_LOGIN_DAY) {
            return ageMs <= ONE_DAY_MS;
        } else if (lastLoginFilter == FILTER_LAST_LOGIN_WEEK) {
            return ageMs <= ONE_WEEK_MS;
        } else if (lastLoginFilter == FILTER_LAST_LOGIN_MONTH) {
            return ageMs <= ONE_MONTH_MS;
        }
        return true;
    }

    /**
     * Filters a list of ChatItems based on online, read/unread status, and sex icon
     * filters.
     * Items with type TYPE_LOAD_MORE are excluded from the input but the caller is
     * expected
     * to re-add a load-more sentinel if needed.
     *
     * @param all          the backing (unfiltered) list
     * @param onlineOnly   if true, only include online users
     * @param statusFilter one of the FILTER_STATUS_* constants
     * @param sexLabels    set of gender labels to filter by (empty = no filter)
     * @return filtered list of ChatItems (TYPE_CHAT only)
     */
    public static List<ChatAdapter.ChatItem> filterChats(
            List<ChatAdapter.ChatItem> all,
            boolean onlineOnly,
            int statusFilter,
            Collection<String> sexLabels) {
        return filterChats(all, onlineOnly, statusFilter, FILTER_LAST_LOGIN_ALL, sexLabels, System.currentTimeMillis());
    }

    public static List<ChatAdapter.ChatItem> filterChats(
            List<ChatAdapter.ChatItem> all,
            boolean onlineOnly,
            int statusFilter,
            int lastLoginFilter,
            Collection<String> sexLabels,
            long now) {

        List<ChatAdapter.ChatItem> filtered = new java.util.ArrayList<>();
        for (ChatAdapter.ChatItem it : all) {
            if (it.type != ChatAdapter.TYPE_CHAT)
                continue;
            if (onlineOnly && !it.isOnline)
                continue;
            if (statusFilter == FILTER_STATUS_READ && it.isUnread)
                continue;
            if (statusFilter == FILTER_STATUS_UNREAD && !it.isUnread)
                continue;

            boolean isChecked = it.otherReadUntil != null && !it.otherReadUntil.isEmpty()
                    && it.lastPosted != null && !it.lastPosted.isEmpty()
                    && !it.isUnread && it.otherReadUntil.compareTo(it.lastPosted) >= 0;
            if (statusFilter == FILTER_STATUS_DELIVERED && isChecked)
                continue;
            if (statusFilter == FILTER_STATUS_RECEIVED && !isChecked)
                continue;

            if (!matchesLastLoginFilter(it.lastConnection, it.isOnline, lastLoginFilter, now))
                continue;

            if (!sexLabels.isEmpty() && !matchesAnySex(it.sexIconUrl, sexLabels))
                continue;
            filtered.add(it);
        }
        return filtered;
    }
}
