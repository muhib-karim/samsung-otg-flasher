/**
 * Shared schemas and triage constants for Universal Android Flasher
 * cloud-only autonomous end-user agent testing.
 */

export const SEVERITY = {
  CRITICAL: "critical",
  HIGH: "high",
  MEDIUM: "medium",
  LOW: "low",
  INFO: "info",
};

export const CONFIDENCE = {
  HIGH: "high",
  MEDIUM: "medium",
  LOW: "low",
};

export const CATEGORY = {
  BROKEN_FLOW: "broken_flow",
  DEAD_END: "dead_end",
  CONFUSING_UX: "confusing_ux",
  ACCESSIBILITY: "accessibility",
  LAYOUT_OVERFLOW: "layout_overflow",
  DARK_MODE: "dark_mode",
  RTL_LOCALE: "rtl_locale",
  OFFLINE_NETWORK: "offline_network",
  CROSS_SURFACE_PARITY: "cross_surface_parity",
  COPY_INCONSISTENCY: "copy_inconsistency",
  CRASH_OR_ERROR: "crash_or_error",
  CATALOG_API: "catalog_api",
  ENVIRONMENT_LIMIT: "environment_limit",
};

/**
 * Create a standardized finding record.
 * Every finding carries concrete reproducible evidence (screen/action/artifact)
 * so the triage judge can separate real product bugs from false positives.
 */
export function createFinding({
  id,
  surface,
  personaId,
  journey,
  category,
  severity,
  confidence = CONFIDENCE.HIGH,
  title,
  userImpact,
  reproSteps = [],
  evidence = {},
  screenshot = null,
  blocking = null,
}) {
  const isBlocking =
    blocking !== null
      ? Boolean(blocking)
      : confidence === CONFIDENCE.HIGH &&
        (severity === SEVERITY.CRITICAL || severity === SEVERITY.HIGH);

  return {
    id,
    surface,
    personaId,
    journey,
    category,
    severity,
    confidence,
    blocking: isBlocking,
    title,
    userImpact,
    reproSteps,
    evidence,
    screenshot,
    timestamp: new Date().toISOString(),
  };
}

/**
 * Create a standardized journey execution record.
 */
export function createJourneyResult({
  id,
  name,
  status, // "passed" | "failed" | "blocked_by_ux" | "skipped_env"
  durationMs,
  summary,
  actions = [],
  screenshots = [],
}) {
  return {
    id,
    name,
    status,
    durationMs,
    summary,
    actions,
    screenshots,
  };
}

/**
 * Known non-product / cloud-runner noise patterns that must be filtered out of
 * product bug counts (recorded separately under filteredFalsePositives).
 */
export function isKnownCloudNoise(message) {
  if (!message) return false;
  const s = String(message);
  return (
    /api\.github\.com\/repos\/.*releases.*(?:403|429|rate limit)/i.test(s) ||
    /Failed to load resource: the server responded with a status of 403 \(\).*api\.github\.com/i.test(s) ||
    /Third-party cookie will be blocked/i.test(s)
  );
}
