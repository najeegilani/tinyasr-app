//! The two windows' pictures: anti-aliased with GDI+ on a transparent bitmap, shown with UpdateLayeredWindow.

use crate::wide;
use std::ptr::{null, null_mut};
use windows_sys::Win32::Foundation::{HWND, POINT, SIZE};
use windows_sys::Win32::Graphics::Gdi::*;
use windows_sys::Win32::Graphics::GdiPlus::*;
use windows_sys::Win32::UI::WindowsAndMessaging::{ULW_ALPHA, UpdateLayeredWindow};

pub const PANEL: u32 = 0xF2E4EAEC;
pub const TEXT: u32 = 0xFF16252B;
pub const ACCENT: u32 = 0xFF0B6B78;
pub const LIVE: u32 = 0xFFC2402F;
pub const WHITE: u32 = 0xFFFFFFFF;
const EDGE: u32 = 0x400B3038;
const PARGB: i32 = 0x000E_200B; // PixelFormat32bppPARGB

pub fn start() {
    unsafe {
        let mut token = 0;
        let input = GdiplusStartupInput { GdiplusVersion: 1, ..std::mem::zeroed() };
        GdiplusStartup(&mut token, &input, null_mut());
    }
}

/// A drawing of the size of one window.
pub struct Canvas {
    dc: HDC,
    bitmap: HBITMAP,
    old: HGDIOBJ,
    image: *mut GpBitmap,
    g: *mut GpGraphics,
    w: i32,
    h: i32,
}

impl Canvas {
    pub fn new(w: i32, h: i32) -> Canvas {
        unsafe {
            let (w, h) = (w.max(1), h.max(1));
            let dc = CreateCompatibleDC(null_mut());
            let mut info: BITMAPINFO = std::mem::zeroed();
            info.bmiHeader = BITMAPINFOHEADER { biSize: size_of::<BITMAPINFOHEADER>() as u32, biWidth: w, biHeight: -h, biPlanes: 1, biBitCount: 32, ..std::mem::zeroed() };
            let mut bits = null_mut();
            let bitmap = CreateDIBSection(dc, &info, DIB_RGB_COLORS, &mut bits, null_mut(), 0);
            let old = SelectObject(dc, bitmap as HGDIOBJ);
            let (mut image, mut g) = (null_mut(), null_mut());
            GdipCreateBitmapFromScan0(w, h, w * 4, PARGB, bits as *const u8, &mut image);
            GdipGetImageGraphicsContext(image as *mut GpImage, &mut g);
            GdipSetSmoothingMode(g, SmoothingModeAntiAlias);
            GdipSetTextRenderingHint(g, TextRenderingHintAntiAlias);
            Canvas { dc, bitmap, old, image, g, w, h }
        }
    }

    pub fn circle(&self, cx: f32, cy: f32, r: f32, color: u32) {
        unsafe {
            let mut b = null_mut();
            GdipCreateSolidFill(color, &mut b);
            GdipFillEllipse(self.g, b as *mut GpBrush, cx - r, cy - r, 2.0 * r, 2.0 * r);
            GdipDeleteBrush(b as *mut GpBrush);
        }
    }

    fn pen(color: u32, width: f32) -> *mut GpPen {
        unsafe {
            let mut p = null_mut();
            GdipCreatePen1(color, width, UnitPixel, &mut p);
            GdipSetPenLineCap197819(p, LineCapRound, LineCapRound, DashCapRound);
            p
        }
    }

    pub fn arc(&self, cx: f32, cy: f32, r: f32, from: f32, sweep: f32, color: u32, width: f32) {
        unsafe {
            let p = Self::pen(color, width);
            GdipDrawArc(self.g, p, cx - r, cy - r, 2.0 * r, 2.0 * r, from, sweep);
            GdipDeletePen(p);
        }
    }

    pub fn line(&self, x1: f32, y1: f32, x2: f32, y2: f32, color: u32, width: f32) {
        unsafe {
            let p = Self::pen(color, width);
            GdipDrawLine(self.g, p, x1, y1, x2, y2);
            GdipDeletePen(p);
        }
    }

    /// A rounded panel with a thin edge.
    pub fn panel(&self, x: f32, y: f32, w: f32, h: f32, r: f32) {
        unsafe {
            let mut path = null_mut();
            GdipCreatePath(FillModeAlternate, &mut path);
            let d = 2.0 * r;
            GdipAddPathArc(path, x, y, d, d, 180.0, 90.0);
            GdipAddPathArc(path, x + w - d, y, d, d, 270.0, 90.0);
            GdipAddPathArc(path, x + w - d, y + h - d, d, d, 0.0, 90.0);
            GdipAddPathArc(path, x, y + h - d, d, d, 90.0, 90.0);
            GdipClosePathFigure(path);
            let mut b = null_mut();
            GdipCreateSolidFill(PANEL, &mut b);
            GdipFillPath(self.g, b as *mut GpBrush, path);
            GdipDeleteBrush(b as *mut GpBrush);
            let p = Self::pen(EDGE, 1.0);
            GdipDrawPath(self.g, p, path);
            GdipDeletePen(p);
            GdipDeletePath(path);
        }
    }

    pub fn text(&self, text: &str, font: &Font, rect: (f32, f32, f32, f32), color: u32, centered: bool, rtl: bool) {
        unsafe {
            let format = format(centered, rtl);
            let mut b = null_mut();
            GdipCreateSolidFill(color, &mut b);
            let r = RectF { X: rect.0, Y: rect.1, Width: rect.2, Height: rect.3 };
            let t = wide(text);
            GdipDrawString(self.g, t.as_ptr(), -1, font.0, &r, format, b as *mut GpBrush);
            GdipDeleteBrush(b as *mut GpBrush);
            GdipDeleteStringFormat(format);
        }
    }

    /// The size of the text, wrapped at `width`.
    pub fn measure(&self, text: &str, font: &Font, width: f32, rtl: bool) -> (f32, f32) {
        unsafe {
            let format = format(false, rtl);
            let layout = RectF { X: 0.0, Y: 0.0, Width: width, Height: 2000.0 };
            let mut out: RectF = std::mem::zeroed();
            let t = wide(text);
            GdipMeasureString(self.g, t.as_ptr(), -1, font.0, &layout, format, &mut out, null_mut(), null_mut());
            GdipDeleteStringFormat(format);
            (out.Width, out.Height)
        }
    }

    /// Puts the drawing on the screen at (x, y).
    pub fn show(&self, window: HWND, x: i32, y: i32) {
        unsafe {
            GdipFlush(self.g, FlushIntentionSync);
            let blend = BLENDFUNCTION { BlendOp: AC_SRC_OVER as u8, BlendFlags: 0, SourceConstantAlpha: 255, AlphaFormat: AC_SRC_ALPHA as u8 };
            UpdateLayeredWindow(window, null_mut(), &POINT { x, y }, &SIZE { cx: self.w, cy: self.h }, self.dc, &POINT { x: 0, y: 0 }, 0, &blend, ULW_ALPHA);
        }
    }
}

fn format(centered: bool, rtl: bool) -> *mut GpStringFormat {
    unsafe {
        let mut f = null_mut();
        GdipCreateStringFormat(0, 0, &mut f);
        if rtl {
            GdipSetStringFormatFlags(f, StringFormatFlagsDirectionRightToLeft);
        }
        if centered {
            GdipSetStringFormatAlign(f, StringAlignmentCenter);
            GdipSetStringFormatLineAlign(f, StringAlignmentCenter);
        }
        f
    }
}

pub struct Font(*mut GpFont);

impl Font {
    /// Segoe UI, which has the Urdu letters too; `size` in pixels.
    pub fn new(size: f32) -> Font {
        unsafe {
            let (mut family, mut font) = (null_mut(), null_mut());
            let name = wide("Segoe UI");
            if GdipCreateFontFamilyFromName(name.as_ptr(), null_mut(), &mut family) != 0 {
                GdipGetGenericFontFamilySansSerif(&mut family);
            }
            let _ = null::<u8>();
            GdipCreateFont(family, size, 0, UnitPixel, &mut font);
            GdipDeleteFontFamily(family);
            Font(font)
        }
    }
}

impl Drop for Font {
    fn drop(&mut self) {
        unsafe {
            GdipDeleteFont(self.0);
        }
    }
}

impl Drop for Canvas {
    fn drop(&mut self) {
        unsafe {
            GdipDeleteGraphics(self.g);
            GdipDisposeImage(self.image as *mut GpImage);
            SelectObject(self.dc, self.old);
            DeleteObject(self.bitmap as HGDIOBJ);
            DeleteDC(self.dc);
        }
    }
}
