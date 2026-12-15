use crate::digest::{crc32_ieee, md5_hex, sha256_hex};
use crate::loke::{align_slice_size, is_valid_pit_magic, parse_pit_binary};
use crate::lz4::{decompress_lz4_block, inspect_lz4_frame, xxh32};
use crate::sparse::inspect_sparse_image;
use crate::tar::inspect_tar_archive;
use crate::wire::{adb_payload_checksum, parse_fastboot_packet, FastbootTag};
use wasm_bindgen::prelude::*;

fn json_escape(s: &str) -> String {
    let mut out = String::with_capacity(s.len() + 2);
    out.push('"');
    for ch in s.chars() {
        match ch {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => {
                use std::fmt::Write as _;
                let _ = write!(out, "\\u{:04x}", c as u32);
            }
            c => out.push(c),
        }
    }
    out.push('"');
    out
}

#[wasm_bindgen]
pub fn wasm_crc32(data: &[u8]) -> u32 {
    crc32_ieee(data)
}

#[wasm_bindgen]
pub fn wasm_md5_hex(data: &[u8]) -> String {
    md5_hex(data)
}

#[wasm_bindgen]
pub fn wasm_sha256_hex(data: &[u8]) -> String {
    sha256_hex(data)
}

#[wasm_bindgen]
pub struct WasmStreamingSha256 {
    inner: Option<crate::digest::StreamingSha256>,
}

#[wasm_bindgen]
impl WasmStreamingSha256 {
    #[wasm_bindgen(constructor)]
    pub fn new() -> Self {
        Self {
            inner: Some(crate::digest::StreamingSha256::new()),
        }
    }

    pub fn update(&mut self, data: &[u8]) {
        if let Some(ref mut hasher) = self.inner {
            hasher.update(data);
        }
    }

    #[wasm_bindgen(js_name = digestHex)]
    pub fn digest_hex(&mut self) -> String {
        match self.inner.take() {
            Some(hasher) => hasher.finalize_hex(),
            None => String::new(),
        }
    }
}

impl Default for WasmStreamingSha256 {
    fn default() -> Self {
        Self::new()
    }
}

#[wasm_bindgen]
pub fn wasm_adb_checksum(data: &[u8]) -> u32 {
    adb_payload_checksum(data)
}

#[wasm_bindgen]
pub fn wasm_xxh32(data: &[u8], seed: u32) -> u32 {
    xxh32(data, seed)
}

#[wasm_bindgen]
pub fn wasm_align_slice_size(unaligned: u32) -> Result<u32, JsValue> {
    align_slice_size(unaligned).map_err(|e| JsValue::from_str(&e.to_string()))
}

#[wasm_bindgen]
pub fn wasm_is_valid_pit_magic(data: &[u8]) -> bool {
    is_valid_pit_magic(data)
}

#[wasm_bindgen]
pub fn wasm_parse_pit_json(data: &[u8]) -> Result<String, JsValue> {
    let pit = parse_pit_binary(data).map_err(|e| JsValue::from_str(&e.to_string()))?;
    let mut json = format!(
        "{{\"magic\":{},\"entryCount\":{},\"unknown1\":{},\"unknown2\":{},\"entries\":[",
        pit.magic, pit.entry_count, pit.unknown1, pit.unknown2
    );
    for (i, e) in pit.entries.iter().enumerate() {
        if i > 0 {
            json.push(',');
        }
        use std::fmt::Write as _;
        let _ = write!(
            json,
            "{{\"binaryType\":{},\"deviceType\":{},\"identifier\":{},\"attributes\":{},\"updateAttributes\":{},\"blockSizeOrOffset\":{},\"blockCount\":{},\"fileOffset\":{},\"fileSize\":{},\"partitionName\":{},\"flashFilename\":{},\"fotaFilename\":{}}}",
            e.binary_type,
            e.device_type,
            e.identifier,
            e.attributes,
            e.update_attributes,
            e.block_size_or_offset,
            e.block_count,
            e.file_offset,
            e.file_size,
            json_escape(&e.partition_name),
            json_escape(&e.flash_filename),
            json_escape(&e.fota_filename)
        );
    }
    json.push_str("]}");
    Ok(json)
}

#[wasm_bindgen]
pub fn wasm_inspect_tar_json(data: &[u8]) -> String {
    let report = inspect_tar_archive(data);
    let mut json = format!(
        "{{\"isValidUstar\":{},\"hasMd5TrailerHint\":{},\"entries\":[",
        report.is_valid_ustar, report.has_md5_trailer_hint
    );
    for (i, e) in report.entries.iter().enumerate() {
        if i > 0 {
            json.push(',');
        }
        use std::fmt::Write as _;
        let _ = write!(
            json,
            "{{\"name\":{},\"sizeBytes\":{},\"isLz4\":{},\"checksumValid\":{}}}",
            json_escape(&e.name),
            e.size_bytes,
            e.is_lz4,
            e.checksum_valid
        );
    }
    json.push_str("]}");
    json
}

#[wasm_bindgen]
pub fn wasm_inspect_sparse_json(data: &[u8]) -> Option<String> {
    let r = inspect_sparse_image(data)?;
    let err_json = match &r.error {
        Some(e) => json_escape(e),
        None => "null".to_string(),
    };
    Some(format!(
        "{{\"majorVersion\":{},\"minorVersion\":{},\"blockSize\":{},\"totalBlocks\":{},\"totalChunks\":{},\"imageChecksum\":{},\"expandedSizeBytes\":{},\"rawChunks\":{},\"fillChunks\":{},\"dontCareChunks\":{},\"crc32Chunks\":{},\"valid\":{},\"error\":{}}}",
        r.major_version,
        r.minor_version,
        r.block_size,
        r.total_blocks,
        r.total_chunks,
        r.image_checksum,
        r.expanded_size_bytes,
        r.raw_chunks,
        r.fill_chunks,
        r.dont_care_chunks,
        r.crc32_chunks,
        r.valid,
        err_json
    ))
}

#[wasm_bindgen]
pub fn wasm_inspect_lz4_frame_json(data: &[u8]) -> Option<String> {
    let info = inspect_lz4_frame(data)?;
    let cs = match info.content_size {
        Some(v) => v.to_string(),
        None => "null".to_string(),
    };
    Some(format!(
        "{{\"valid\":{},\"blockIndependence\":{},\"hasBlockChecksum\":{},\"hasContentSize\":{},\"hasContentChecksum\":{},\"blockMaxSizeBytes\":{},\"contentSize\":{},\"headerSize\":{},\"headerChecksumOk\":{}}}",
        info.valid,
        info.block_independence,
        info.has_block_checksum,
        info.has_content_size,
        info.has_content_checksum,
        info.block_max_size_bytes,
        cs,
        info.header_size,
        info.header_checksum_ok
    ))
}

#[wasm_bindgen]
pub fn wasm_decompress_lz4_block(src: &[u8], max_output: usize) -> Result<Vec<u8>, JsValue> {
    decompress_lz4_block(src, max_output).map_err(|e| JsValue::from_str(&e.to_string()))
}

#[wasm_bindgen]
pub fn wasm_parse_fastboot_json(raw: &[u8]) -> Option<String> {
    let pkt = parse_fastboot_packet(raw)?;
    let tag_str = match pkt.tag {
        FastbootTag::Info => "INFO",
        FastbootTag::Text => "TEXT",
        FastbootTag::Okay => "OKAY",
        FastbootTag::Data => "DATA",
        FastbootTag::Fail => "FAIL",
        FastbootTag::Unknown => "UNKNOWN",
    };
    Some(format!(
        "{{\"tag\":\"{}\",\"payload\":{}}}",
        tag_str,
        json_escape(&pkt.payload)
    ))
}
