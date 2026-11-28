/*
 * Copyright 2026-2026 the original author or authors.
 */

package io.modelcontextprotocol.modern;

import io.modelcontextprotocol.util.Assert;
import org.jspecify.annotations.Nullable;

/**
 * The URI rules of the Skills extension (SEP-2640): the canonical comparison key of a
 * URI, and what a skill URI and a skill directory URI must be, so that a skill's files
 * are within its directory. The wire types of {@link SkillsSchema} delegate to these
 * rules, so each rule has one implementation, and a host that reads skill files itself
 * can apply the same rules.
 * <p>
 * The rules are structural: they refuse a URI that leaves the skill directory ({@code .}
 * and {@code ..} segments, an empty segment, an escaped separator or NUL) or is not a
 * plain path ({@code ?}, {@code #}, a backslash, no scheme). They are not a file-system
 * policy: a host that maps a skill URI onto a path must still apply its own (see the
 * client documentation).
 * <p>
 * Beta extension (SEP-2640), may change in a minor release.
 *
 * @author Alexandros Pappas
 */
public final class SkillUris {

	private SkillUris() {
	}

	/**
	 * {@code /} and the name of a skill file: what the URI of a skill ends with.
	 */
	static final String SKILL_FILE_SUFFIX = "/" + SkillsSchema.SKILL_FILE_NAME;

	// ---------------------------
	// URI rules, and the canonical comparison key
	// ---------------------------

	/**
	 * Whether {@code path}, the {@code /}-separated rest of a URI, is within a root: no
	 * empty segment, no {@code .} or {@code ..} segment, and no {@code ?}, {@code #} or
	 * backslash, escaped or not: {@code %2F}, {@code %5C} and {@code %00} (a host that
	 * decodes once would read a separator or NUL). It is judged on a canonical key, in
	 * which the escapes of unreserved characters are decoded, so {@code %2e%2e} is
	 * {@code ..}, and the hex of the other escapes is upper case.
	 */
	static boolean isSafePath(String path) {
		if (path.indexOf('?') >= 0 || path.indexOf('#') >= 0 || path.indexOf('\\') >= 0 || path.contains("%2F")
				|| path.contains("%5C") || path.contains("%00")) {
			return false;
		}
		for (String segment : path.split("/", -1)) {
			if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
				return false;
			}
		}
		return true;
	}

	private static boolean isAsciiLetter(char c) {
		return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
	}

	/**
	 * The byte of the percent-escape at {@code index} of {@code text}, which must end by
	 * {@code limit}, or -1 if there is none.
	 */
	private static int escapeAt(String text, int index, int limit) {
		if (text.charAt(index) != '%' || index + 2 >= limit) {
			return -1;
		}
		int high = hexValue(text.charAt(index + 1));
		int low = hexValue(text.charAt(index + 2));
		return high < 0 || low < 0 ? -1 : high << 4 | low;
	}

	private static int hexValue(char c) {
		if (c >= '0' && c <= '9') {
			return c - '0';
		}
		if (c >= 'a' && c <= 'f') {
			return c - 'a' + 10;
		}
		return c >= 'A' && c <= 'F' ? c - 'A' + 10 : -1;
	}

	/**
	 * The canonical form of a URI for comparing two URIs, which this extension does
	 * wherever it asks whether two URIs are the same or one is within another. Two URIs
	 * that name the same file in the ways RFC 3986 §6.2.2 (case and percent-encoding
	 * normalisation) calls equivalent have the same key; the scheme-based normalisation
	 * of §6.2.3, such as dropping a default port, is not done:
	 * <ul>
	 * <li>the scheme and the host are lower case (ASCII); the userinfo, which is
	 * case-sensitive, and the path are not
	 * <li>the hex digits of a percent-escape are upper case ({@code %c3%a9} is
	 * {@code %C3%A9})
	 * <li>a percent-escape of an unreserved character ({@code A-Z a-z 0-9 - . _ ~}) is
	 * decoded ({@code %7E} is {@code ~})
	 * </ul>
	 * Everything else is unchanged: an escape of a reserved character stays one, so
	 * {@code %2F} is not {@code /}, and {@code %26} is not {@code &}. A {@code %} that is
	 * not followed by two hex digits is kept as it is.
	 * <p>
	 * The key is computed in one left-to-right pass over the URI, in time linear in its
	 * length, and what is decoded is never scanned again. A decoded hex digit that would
	 * complete the escape that a preceding stray {@code %} starts is therefore left
	 * escaped, so {@code %%37%45} is {@code %%37E} and not {@code ~}. Applying the
	 * function to its own result gives the same result.
	 * @param uri the URI, not {@code null}
	 * @return the key, to compare with {@code equals} or {@code startsWith}; not
	 * necessarily a valid URI
	 */
	public static String uriKey(String uri) {
		Assert.notNull(uri, "uri must not be null");
		return key(uri, true);
	}

	/**
	 * The {@link #uriKey canonical key} of {@code uri}, with the case of the host kept if
	 * not {@code lowerHost}.
	 */
	private static String key(String uri, boolean lowerHost) {
		StringBuilder key = new StringBuilder(uri.length());
		int schemeEnd = schemeEnd(uri);
		int pathStart = 0;
		if (schemeEnd > 0) {
			for (int i = 0; i < schemeEnd; i++) {
				key.append(lowerAscii(uri.charAt(i)));
			}
			key.append(':');
			pathStart = schemeEnd + 1;
			if (uri.startsWith("//", pathStart)) {
				int authorityStart = pathStart + 2;
				int authorityEnd = authorityStart;
				int hostStart = authorityStart;
				while (authorityEnd < uri.length() && "/?#".indexOf(uri.charAt(authorityEnd)) < 0) {
					if (uri.charAt(authorityEnd) == '@') {
						hostStart = authorityEnd + 1;
					}
					authorityEnd++;
				}
				key.append("//");
				// the userinfo, '@' included, keeps its case
				appendWithNormalisedEscapes(key, uri, authorityStart, hostStart, false, true);
				appendWithNormalisedEscapes(key, uri, hostStart, authorityEnd, lowerHost, true);
				pathStart = authorityEnd;
			}
		}
		else {
			// Not a scheme. If a ':' ends the first segment, decoding the text before it
			// could make a scheme, and the key of the key would differ.
			int colon = 0;
			while (colon < uri.length() && "/?#:".indexOf(uri.charAt(colon)) < 0) {
				colon++;
			}
			if (colon < uri.length() && uri.charAt(colon) == ':') {
				appendWithNormalisedEscapes(key, uri, 0, colon, false, false);
				pathStart = colon;
			}
		}
		appendWithNormalisedEscapes(key, uri, pathStart, uri.length(), false, true);
		return key.toString();
	}

	/**
	 * Whether {@code uri} can be the URI of a directory of the skill namespaces, which is
	 * what {@code resources/directory/read} takes: written without a trailing slash (see
	 * <em>Directory Resources</em> in the Skills specification), and a safe skill root by
	 * the rules that {@link #isSkillMdUri(String)} applies to the directory of a
	 * {@code SKILL.md} (a scheme, no {@code .}, {@code ..} or empty segment, and so on,
	 * judged through the {@link #uriKey canonical key}). So {@code skill://acme/refunds}
	 * and {@code skill://acme/refunds/examples} are, {@code skill://acme/..},
	 * {@code skill://acme/refunds/}, {@code x/y} and the empty string are not.
	 * <p>
	 * This is the one rule: the server refuses a directory read of a URI that fails it
	 * before it asks the repository, the client refuses to send one, and
	 * {@link SkillsSchema.ReadResourceDirectoryResult#violations(String)} reports an
	 * answer for one.
	 * @param uri the directory URI as it was written
	 */
	public static boolean isSafeDirectoryUri(String uri) {
		Assert.notNull(uri, "uri must not be null");
		return !uri.endsWith("/") && isSafeRoot(uriKey(uri));
	}

	/** The index of the {@code :} that ends the scheme of {@code uri}, or -1. */
	private static int schemeEnd(String uri) {
		for (int i = 0; i < uri.length(); i++) {
			char c = uri.charAt(i);
			if (c == ':') {
				return i > 0 ? i : -1;
			}
			boolean schemeCharacter = isAsciiLetter(c)
					|| (i > 0 && ((c >= '0' && c <= '9') || c == '+' || c == '-' || c == '.'));
			if (!schemeCharacter) {
				return -1;
			}
		}
		return -1;
	}

	private static char lowerAscii(char c) {
		return c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c;
	}

	/**
	 * Appends {@code uri[from, to)}: escapes of unreserved characters decoded, the hex of
	 * the other escapes in upper case, and, if {@code lower}, ASCII letters in lower case
	 * (also the decoded ones). If not {@code decode}, no escape is decoded.
	 */
	private static void appendWithNormalisedEscapes(StringBuilder key, String uri, int from, int to, boolean lower,
			boolean decode) {
		for (int i = from; i < to; i++) {
			char c = uri.charAt(i);
			int value = c == '%' ? escapeAt(uri, i, to) : -1;
			if (value < 0) {
				key.append(lower ? lowerAscii(c) : c);
			}
			else if (decode && isUnreserved(value) && !completesAnEscape(key, value)) {
				key.append(lower ? lowerAscii((char) value) : (char) value);
				i += 2;
			}
			else {
				key.append('%').append(HEX.charAt(value >> 4)).append(HEX.charAt(value & 15));
				i += 2;
			}
		}
	}

	/**
	 * Whether decoding {@code value}, an unreserved character, would turn the end of
	 * {@code key} into a percent-escape: a hex digit after a stray {@code %} or after a
	 * stray {@code %} and one hex digit.
	 */
	private static boolean completesAnEscape(StringBuilder key, int value) {
		int length = key.length();
		return hexValue((char) value) >= 0 && length > 0 && (key.charAt(length - 1) == '%'
				|| (length > 1 && key.charAt(length - 2) == '%' && hexValue(key.charAt(length - 1)) >= 0));
	}

	private static final String HEX = "0123456789ABCDEF";

	private static boolean isUnreserved(int value) {
		return (value >= 'a' && value <= 'z') || (value >= 'A' && value <= 'Z') || (value >= '0' && value <= '9')
				|| value == '-' || value == '.' || value == '_' || value == '~';
	}

	/**
	 * Whether {@code uri} is the URI of a {@code SKILL.md} in a skill directory, which is
	 * what the {@code uri} of a skill, and of a {@code skills/get} request, must be
	 * (SEP-2640): by its {@link #uriKey canonical key} it ends with {@code /SKILL.md},
	 * and what precedes that is a safe skill root, as
	 * {@link SkillsSchema.Skill#violations()} requires of a skill's own URI. So
	 * {@code /SKILL.md}, {@code skill:///SKILL.md} and {@code SKILL.md}, which have no
	 * skill directory, and a URI with a query, a fragment or a {@code ..} segment are
	 * not.
	 * <p>
	 * This is the one rule: {@link SkillsSchema.Skill#violations()} reports a URI exactly
	 * when this is {@code false}, and the clients refuse a {@code skills/get} for such a
	 * URI before sending it.
	 */
	public static boolean isSkillMdUri(String uri) {
		String root = skillRoot(uri);
		return root != null && isSafeRoot(root);
	}

	/**
	 * The root of the skill whose {@code SKILL.md} is at {@code uri}, as a canonical key,
	 * or {@code null} if the key of {@code uri} doesn't end with {@code /SKILL.md}.
	 */
	static @Nullable String skillRoot(String uri) {
		String key = uriKey(uri);
		return key.endsWith(SKILL_FILE_SUFFIX) ? key.substring(0, key.length() - SKILL_FILE_SUFFIX.length()) : null;
	}

	/**
	 * The name that the skill whose {@code SKILL.md} is at {@code uri} must have: the
	 * last segment of its root, or {@code null} where {@link #skillRoot} is {@code null},
	 * so also for a URI whose authority is {@code SKILL.md} ({@code skill://SKILL.md}),
	 * which has no skill directory. The spec has the name equal that segment, and a name
	 * is lower case, so the case of the segment is kept, also where it is the authority
	 * ({@code skill://Refunds/SKILL.md}) that {@link #uriKey} otherwise lowers. An escape
	 * of an unreserved character is decoded, as in the key.
	 */
	static @Nullable String nameSegment(String uri) {
		if (skillRoot(uri) == null) {
			return null;
		}
		String key = key(uri, false);
		return finalSegment(key.substring(0, key.length() - SKILL_FILE_SUFFIX.length()));
	}

	/**
	 * Whether the file with the key {@code entryKey} is within the root with
	 * {@code rootKey}.
	 */
	static boolean isFileWithin(String rootKey, String entryKey) {
		String prefix = rootKey + "/";
		return entryKey.startsWith(prefix) && isSafePath(entryKey.substring(prefix.length()));
	}

	/**
	 * The skill root is safe if it has a scheme, and the {@code /}-separated parts after
	 * it (and after the {@code //} that introduces an authority) are a safe path: none is
	 * empty, {@code .} or {@code ..}, and there is no {@code ?}, {@code #}, backslash,
	 * {@code %2F}, {@code %5C} or {@code %00}. A {@code skill:} URI must have an
	 * authority, the name, as in {@code skill://<name>/...}; another scheme may have an
	 * empty one, as in {@code file:///srv/skills/a}, or none and no path at all, as in
	 * {@code urn:skills:x}. A path that follows the scheme with one slash,
	 * {@code file:/srv/skills/a}, is not safe: its first segment is empty, so it must be
	 * written {@code file:///srv/skills/a}. A root without a scheme ({@code x}, from
	 * {@code x/SKILL.md}) is not safe: the URI of a skill is a full resource URI
	 * (SEP-2640).
	 */
	static boolean isSafeRoot(String root) {
		int schemeEnd = schemeEnd(root);
		if (schemeEnd < 0) {
			return false;
		}
		boolean skill = root.substring(0, schemeEnd).equalsIgnoreCase("skill");
		String rest = root.substring(schemeEnd + 1);
		if (rest.startsWith("//")) {
			rest = rest.substring(2);
			if (!skill && rest.startsWith("/")) {
				rest = rest.substring(1);
			}
		}
		else if (skill) {
			return false;
		}
		return isSafePath(rest);
	}

	/**
	 * The last segment of the root with the key {@code rootKey}: the skill's name. In an
	 * opaque root without a path ({@code urn:skills:x}) it is what follows the last
	 * {@code :}.
	 */
	static String finalSegment(String rootKey) {
		int slash = rootKey.lastIndexOf('/');
		return slash >= 0 ? rootKey.substring(slash + 1) : rootKey.substring(rootKey.lastIndexOf(':') + 1);
	}

}
