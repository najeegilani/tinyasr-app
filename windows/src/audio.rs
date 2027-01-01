//! The microphone: 16 kHz mono through waveIn, which Windows resamples to whatever the device runs at.

use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;
use windows_sys::Win32::Media::Audio::*;

/// 100 ms.
const CHUNK: usize = 1600;

/// Records while `recording` is set, handing over 100 ms at a time. False if the microphone could not be used.
#[cfg(not(feature = "testmic"))]
pub fn record(recording: &AtomicBool, mut take: impl FnMut(Vec<f32>)) -> bool {
    const BUFFERS: usize = 20;
    unsafe {
        let format = WAVEFORMATEX {
            wFormatTag: WAVE_FORMAT_PCM as u16,
            nChannels: 1,
            nSamplesPerSec: 16_000,
            nAvgBytesPerSec: 32_000,
            nBlockAlign: 2,
            wBitsPerSample: 16,
            cbSize: 0,
        };
        let mut device: HWAVEIN = std::ptr::null_mut();
        let r = waveInOpen(&mut device, WAVE_MAPPER, &format, 0, 0, CALLBACK_NULL);
        if r != 0 {
            crate::log(&format!("waveInOpen: {r}"));
            return false;
        }
        let size = size_of::<WAVEHDR>() as u32;
        let mut data = vec![[0i16; CHUNK]; BUFFERS];
        let mut headers: Vec<WAVEHDR> = (0..BUFFERS).map(|_| std::mem::zeroed()).collect();
        let mut ok = true;
        for (h, d) in headers.iter_mut().zip(data.iter_mut()) {
            h.lpData = d.as_mut_ptr().cast();
            h.dwBufferLength = (CHUNK * 2) as u32;
            ok &= waveInPrepareHeader(device, h, size) == 0 && waveInAddBuffer(device, h, size) == 0;
        }
        ok &= waveInStart(device) == 0;
        let mut next = 0;
        let mut silent_for = 0;
        let samples = |h: &WAVEHDR| -> Vec<f32> {
            let n = h.dwBytesRecorded as usize / 2;
            std::slice::from_raw_parts(h.lpData as *const i16, n).iter().map(|&s| f32::from(s) / 32768.0).collect()
        };
        while ok && recording.load(Ordering::SeqCst) {
            let h = &mut headers[next];
            if std::ptr::read_volatile(h as *const WAVEHDR).dwFlags & WHDR_DONE == 0 {
                std::thread::sleep(Duration::from_millis(10));
                silent_for += 10;
                ok = silent_for < 3000; // the device went away
                continue;
            }
            silent_for = 0;
            take(samples(h));
            h.dwFlags &= !WHDR_DONE;
            h.dwBytesRecorded = 0;
            ok = waveInAddBuffer(device, h, size) == 0;
            next = (next + 1) % BUFFERS;
        }
        // the part of a buffer recorded so far is the end of the last word
        waveInReset(device);
        for i in 0..BUFFERS {
            let h = &headers[(next + i) % BUFFERS];
            if ok && h.dwFlags & WHDR_DONE != 0 && h.dwBytesRecorded > 0 {
                take(samples(h));
            }
        }
        for h in headers.iter_mut() {
            waveInUnprepareHeader(device, h, size);
        }
        waveInClose(device);
        ok
    }
}

/// Development only: plays the WAV file (16 kHz mono 16-bit) named by VOICETYPING_WAV in real time, then silence.
#[cfg(feature = "testmic")]
pub fn record(recording: &AtomicBool, mut take: impl FnMut(Vec<f32>)) -> bool {
    let Some(samples) = std::env::var_os("VOICETYPING_WAV").and_then(|p| crate::wav(std::path::Path::new(&p))) else { return false };
    let mut at = 0;
    while recording.load(Ordering::SeqCst) {
        std::thread::sleep(Duration::from_millis(100));
        let mut chunk = samples[at.min(samples.len())..(at + CHUNK).min(samples.len())].to_vec();
        chunk.resize(CHUNK, 0.0);
        at += CHUNK;
        take(chunk);
    }
    true
}
