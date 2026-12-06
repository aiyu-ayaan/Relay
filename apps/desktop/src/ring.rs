//! "Find this computer": a loud repeating chime while the phone rings it
//! (`find.ring`), until Stop, `find.stop` or [`MAX_RING`]. The chime is
//! generated once into a WAV file, so no sound theme or audio crate is needed.

use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::sync::Mutex;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant};

pub const MAX_RING: Duration = Duration::from_secs(30);

static RINGING: Mutex<Option<Arc<AtomicBool>>> = Mutex::new(None);

/// Starts ringing (no-op if already ringing); `done` runs on the player thread when it ends by itself.
pub fn start(dir: &Path, done: impl FnOnce() + Send + 'static) {
    let mut r = RINGING.lock().unwrap_or_else(|e| e.into_inner());
    if r.is_some() {
        return;
    }
    let stop = Arc::new(AtomicBool::new(false));
    *r = Some(stop.clone());
    let path = dir.join("find-chime.wav");
    std::thread::spawn(move || {
        if !path.exists()
            && let Err(e) = std::fs::create_dir_all(path.parent().unwrap_or(Path::new(".")))
                .and_then(|()| std::fs::write(&path, chime()))
        {
            tracing::warn!("write ring sound: {e}");
        }
        play(&path, &stop);
        let mine = {
            let mut r = RINGING.lock().unwrap_or_else(|e| e.into_inner());
            let mine = r.as_ref().is_some_and(|s| Arc::ptr_eq(s, &stop));
            if mine {
                *r = None;
            }
            mine
        };
        if mine && !stop.load(Ordering::Relaxed) {
            done();
        }
    });
}

pub fn stop() {
    if let Some(s) = RINGING.lock().unwrap_or_else(|e| e.into_inner()).take() {
        s.store(true, Ordering::Relaxed);
    }
}

#[cfg(not(windows))]
fn play(path: &PathBuf, stop: &AtomicBool) {
    let started = Instant::now();
    // PipeWire, then PulseAudio, then bare ALSA: whichever the system has.
    let players = ["pw-play", "paplay", "aplay"];
    let Some(player) = players.iter().find(|p| which(p)) else {
        tracing::warn!("no audio player found ({players:?}); cannot ring");
        return;
    };
    while !stop.load(Ordering::Relaxed) && started.elapsed() < MAX_RING {
        let Ok(mut child) = std::process::Command::new(player)
            .arg(path)
            .stdout(std::process::Stdio::null())
            .stderr(std::process::Stdio::null())
            .spawn()
        else {
            return;
        };
        loop {
            if stop.load(Ordering::Relaxed) || started.elapsed() >= MAX_RING {
                let _ = child.kill();
                let _ = child.wait();
                return;
            }
            match child.try_wait() {
                Ok(Some(_)) => break,
                Ok(None) => std::thread::sleep(Duration::from_millis(100)),
                Err(_) => return,
            }
        }
    }
}

#[cfg(not(windows))]
fn which(cmd: &str) -> bool {
    std::env::var_os("PATH")
        .is_some_and(|p| std::env::split_paths(&p).any(|d| d.join(cmd).is_file()))
}

#[cfg(windows)]
fn play(path: &PathBuf, stop: &AtomicBool) {
    use std::os::windows::ffi::OsStrExt;
    use windows_sys::Win32::Media::Audio::{PlaySoundW, SND_ASYNC, SND_FILENAME, SND_LOOP};
    let wide: Vec<u16> = path.as_os_str().encode_wide().chain(Some(0)).collect();
    // SAFETY: `wide` is a NUL-terminated path that outlives the call; a null name stops playback.
    unsafe {
        PlaySoundW(
            wide.as_ptr(),
            std::ptr::null_mut(),
            SND_FILENAME | SND_ASYNC | SND_LOOP,
        )
    };
    let started = Instant::now();
    while !stop.load(Ordering::Relaxed) && started.elapsed() < MAX_RING {
        std::thread::sleep(Duration::from_millis(100));
    }
    unsafe { PlaySoundW(std::ptr::null(), std::ptr::null_mut(), 0) };
}

/// About 1.3 s of 16-bit mono PCM: two rising two-note chimes, then a pause.
fn chime() -> Vec<u8> {
    const RATE: u32 = 44_100;
    let mut pcm: Vec<i16> = Vec::new();
    let tone = |hz: f32, ms: u32, pcm: &mut Vec<i16>| {
        let n = RATE * ms / 1000;
        for i in 0..n {
            let t = i as f32 / RATE as f32;
            // 5 ms fade in and out so the notes do not click.
            let edge = (i.min(n - i) as f32 / (RATE as f32 * 0.005)).min(1.0);
            let v = (t * hz * std::f32::consts::TAU).sin() * 0.8 * edge;
            pcm.push((v * i16::MAX as f32) as i16);
        }
    };
    for _ in 0..2 {
        tone(880.0, 160, &mut pcm);
        tone(0.0, 60, &mut pcm);
        tone(1318.5, 220, &mut pcm);
        tone(0.0, 120, &mut pcm);
    }
    tone(0.0, 220, &mut pcm);
    let data_len = (pcm.len() * 2) as u32;
    let mut w = Vec::with_capacity(44 + data_len as usize);
    w.extend_from_slice(b"RIFF");
    w.extend_from_slice(&(36 + data_len).to_le_bytes());
    w.extend_from_slice(b"WAVEfmt ");
    w.extend_from_slice(&16u32.to_le_bytes());
    w.extend_from_slice(&1u16.to_le_bytes()); // PCM
    w.extend_from_slice(&1u16.to_le_bytes()); // mono
    w.extend_from_slice(&RATE.to_le_bytes());
    w.extend_from_slice(&(RATE * 2).to_le_bytes());
    w.extend_from_slice(&2u16.to_le_bytes());
    w.extend_from_slice(&16u16.to_le_bytes());
    w.extend_from_slice(b"data");
    w.extend_from_slice(&data_len.to_le_bytes());
    for s in pcm {
        w.extend_from_slice(&s.to_le_bytes());
    }
    w
}

#[cfg(test)]
mod tests {
    #[test]
    fn chime_is_a_valid_wav() {
        let w = super::chime();
        assert_eq!(&w[..4], b"RIFF");
        assert_eq!(&w[8..16], b"WAVEfmt ");
        let data = u32::from_le_bytes(w[40..44].try_into().unwrap()) as usize;
        assert_eq!(w.len(), 44 + data);
        assert!(data > 44_100 * 2, "longer than a second");
    }
}
