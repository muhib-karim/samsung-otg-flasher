import type { UsbBulkTransport } from "@samsung-otg-flasher/loke-protocol";

export type AtResponseKind = "OK" | "AT_COMMAND_REJECTED_CME_ERROR" | "ERROR" | "UNKNOWN";

export interface ParsedAtResponse {
  kind: AtResponseKind;
  raw: string;
  fields?: Record<string, string>;
}

export const AT_REBOOT_DOWNLOAD_CMD = "AT+SUDDLMOD=0,0\r";

export function buildAtCommand(command: string): Uint8Array {
  const trimmed = command.replace(/[\r\n]+$/g, "");
  return new TextEncoder().encode(`${trimmed}\r\n`);
}

export function buildAtRebootDownloadCommand(): Uint8Array {
  return new TextEncoder().encode(AT_REBOOT_DOWNLOAD_CMD);
}

export function parseAtResponse(raw: string): ParsedAtResponse {
  if (/\+CME ERROR/i.test(raw)) {
    return { kind: "AT_COMMAND_REJECTED_CME_ERROR", raw };
  }

  const fields: Record<string, string> = {};
  const pairRegex = /([A-Z0-9_]+)\(([^)]*)\)/g;
  let m: RegExpExecArray | null;
  while ((m = pairRegex.exec(raw)) !== null) {
    fields[m[1]!] = m[2]!;
  }

  if (/\bOK\b/.test(raw)) {
    return {
      kind: "OK",
      raw,
      fields: Object.keys(fields).length > 0 ? fields : undefined,
    };
  }
  if (/\bERROR\b/.test(raw)) {
    return { kind: "ERROR", raw };
  }
  return { kind: "UNKNOWN", raw };
}

export interface SamsungAtProbeResult {
  alive: boolean;
  model: string | null;
  firmwareVersion: string | null;
  rebootStatus: AtResponseKind | "NOT_REQUESTED";
}

export async function probeSamsungAtModem(
  transport: UsbBulkTransport,
  attemptDownloadReboot = false,
  timeoutMs = 3000,
): Promise<SamsungAtProbeResult> {
  const dec = new TextDecoder("ascii");

  await transport.bulkOut(buildAtCommand("AT"), timeoutMs);
  const pingRes = parseAtResponse(dec.decode(await transport.bulkIn(512, timeoutMs)));
  if (pingRes.kind !== "OK") {
    return { alive: false, model: null, firmwareVersion: null, rebootStatus: "NOT_REQUESTED" };
  }

  await transport.bulkOut(buildAtCommand("AT+DEVCONINFO"), timeoutMs);
  const infoRes = parseAtResponse(dec.decode(await transport.bulkIn(1024, timeoutMs)));
  const model = infoRes.fields?.MN ?? null;
  const firmwareVersion = infoRes.fields?.VER ?? null;

  let rebootStatus: AtResponseKind | "NOT_REQUESTED" = "NOT_REQUESTED";
  if (attemptDownloadReboot) {
    await transport.bulkOut(buildAtCommand("AT+FUS?"), timeoutMs);
    const fusRes = parseAtResponse(dec.decode(await transport.bulkIn(512, timeoutMs)));
    rebootStatus = fusRes.kind;
  }

  return { alive: true, model, firmwareVersion, rebootStatus };
}
