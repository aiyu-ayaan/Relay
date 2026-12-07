//! The call window (`ui/call.slint`): a small always-on-top window in the top-right corner, like a phone's
//! heads-up call card. A call never raises or covers the main window (development/docs/07-calls-and-media.md §4).

use std::cell::{Cell, OnceCell};

use slint::ComponentHandle;
use slint::winit_030::{WinitWindowAccessor, winit};

use crate::{AppWindow, CallWindow};

/// Gap between the card and the screen edges, in logical pixels.
const MARGIN: f64 = 16.0;

thread_local! {
    static WIN: OnceCell<CallWindow> = const { OnceCell::new() };
    /// True while the call window is being created, so the winit hook can tell it from the main window.
    static CREATING: Cell<bool> = const { Cell::new(false) };
    /// The user hid the window for this call; it comes back with the next call.
    static HIDDEN: Cell<bool> = const { Cell::new(false) };
}

/// Winit attributes for every window Relay creates: the call window must not take focus from what the user is
/// typing, and on X11 it is a notification (no taskbar entry, stacked above). Wayland compositors ignore both and
/// place the window themselves.
pub fn attributes(a: winit::window::WindowAttributes) -> winit::window::WindowAttributes {
    if !CREATING.with(Cell::get) {
        return a;
    }
    let a = a.with_active(false);
    #[cfg(all(unix, not(target_os = "macos")))]
    let a = {
        use winit::platform::x11::{WindowAttributesExtX11, WindowType};
        a.with_x11_window_type(vec![WindowType::Notification])
    };
    a
}

/// Creates the window, hidden. `cmd` sends answer / decline / hangup to the phone.
pub fn init(
    main: &AppWindow,
    cmd: impl Fn(&str) + 'static,
    continue_here: impl Fn() + 'static,
    setup_bt: impl Fn() + 'static,
) {
    CREATING.with(|c| c.set(true));
    let w = CallWindow::new().expect("create call window");
    CREATING.with(|c| c.set(false));
    w.on_cmd(move |c| cmd(&c));
    w.on_continue_here(continue_here);
    w.on_setup_bt(setup_bt);
    let me = w.as_weak();
    w.on_dismiss(move || {
        HIDDEN.with(|h| h.set(true));
        if let Some(w) = me.upgrade() {
            let _ = w.hide();
        }
    });
    let m = main.as_weak();
    w.on_open_app(move || {
        if let Some(m) = m.upgrade() {
            m.set_page(crate::Page::Phone);
            let _ = m.show();
        }
    });
    WIN.with(|c| {
        let _ = c.set(w);
    });
}

/// Mirrors the main window's call state into the call window and shows or hides it.
pub fn sync(main: &AppWindow) {
    WIN.with(|c| {
        let Some(w) = c.get() else { return };
        let state = main.get_call_state();
        // Offline phones already read idle; a call seen only over Bluetooth still shows.
        if state == "idle" {
            HIDDEN.with(|h| h.set(false));
            w.set_failed(false);
            if w.window().is_visible() {
                let _ = w.hide();
            }
            w.set_state("idle".into());
            return;
        }
        if w.get_state() != state {
            w.set_seconds(0);
        }
        w.set_state(state);
        w.set_number(main.get_call_number());
        w.set_name(main.get_call_name());
        w.set_dir(main.get_call_dir());
        w.set_app(main.get_call_app());
        w.set_phone_name(main.get_phone_name());
        w.set_dark(main.get_is_dark());
        if !HIDDEN.with(Cell::get) && !w.window().is_visible() {
            let _ = w.show();
            place(w);
        }
    });
}

pub fn set_bt_ready(ready: bool) {
    WIN.with(|c| {
        if let Some(w) = c.get() {
            w.set_bt_ready(ready);
        }
    });
}

pub fn set_failed() {
    WIN.with(|c| {
        if let Some(w) = c.get() {
            w.set_failed(true);
        }
    });
}

/// Top-right corner of the monitor the window opened on.
fn place(w: &CallWindow) {
    w.window().with_winit_window(|ww: &winit::window::Window| {
        let Some(m) = ww.current_monitor().or_else(|| ww.primary_monitor()) else {
            return;
        };
        let gap = (MARGIN * ww.scale_factor()) as i32;
        let (pos, size, mine) = (m.position(), m.size(), ww.outer_size());
        ww.set_outer_position(winit::dpi::PhysicalPosition::new(
            pos.x + size.width as i32 - mine.width as i32 - gap,
            pos.y + gap,
        ));
    });
}
