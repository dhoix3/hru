using System;
using System.Collections.Generic;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.Drawing.Text;
using System.IO;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Windows.Forms;
using Microsoft.Win32;

namespace HryuPc
{
    static class Program
    {
        [DllImport("user32.dll")]
        static extern bool SetProcessDPIAware();

        [STAThread]
        static void Main(string[] args)
        {
            bool test = false;
            bool mute = false;
            bool keepVolume = false;
            bool restoreOnly = false;
            bool checkSound = false;
            string artPath = null;
            int seconds = 30;

            for (int i = 0; i < args.Length; i++)
            {
                string a = args[i].ToLowerInvariant();
                if (a == "--test") { test = true; mute = true; seconds = 8; }
                else if (a == "--mute") mute = true;
                else if (a == "--check-sound") checkSound = true;
                else if (a == "--no-volume") keepVolume = true;
                else if (a == "--restore") restoreOnly = true;
                else if (a == "--art")
                {
                    artPath = i + 1 < args.Length ? args[i + 1] : "hryu_wallpaper.png";
                    i++;
                }
                else if (a == "--seconds" && i + 1 < args.Length)
                {
                    int parsed;
                    if (int.TryParse(args[i + 1], out parsed)) seconds = parsed;
                    i++;
                }
            }

            if (restoreOnly)
            {
                WallpaperGuard.RestoreSaved();
                return;
            }

            if (checkSound)
            {
                var player = new OinkPlayer(new Random());
                Trace.Write("проверка звука: " + player.Count + " файлов");
                for (int i = 0; i < player.Count; i++)
                {
                    player.PlayOnly(i);
                    System.Threading.Thread.Sleep(350);
                }
                player.Dispose();
                return;
            }

            if (artPath != null)
            {
                try { SetProcessDPIAware(); }
                catch { }
                Bitmap art = PigArt.Wallpaper(1920, 1080, 1f);
                art.Save(artPath, ImageFormat.Png);
                art.Dispose();
                return;
            }

            try { SetProcessDPIAware(); }
            catch { }

            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            Application.Run(new PrankApp(test, mute, keepVolume, Math.Max(3, seconds)));
        }
    }

    /// <summary>Короткий диагностический журнал рядом с временными файлами.</summary>
    static class Trace
    {
        static readonly object Gate = new object();

        public static string Dir
        {
            get { return Path.Combine(Path.GetTempPath(), "hryu_pc"); }
        }

        public static void Write(string message)
        {
            try
            {
                Directory.CreateDirectory(Dir);
                lock (Gate)
                {
                    File.AppendAllText(
                        Path.Combine(Dir, "log.txt"),
                        DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss") + "  " + message +
                            Environment.NewLine);
                }
            }
            catch { }
        }
    }

    // ------------------------------------------------------------- WinAPI

    static class Win32
    {
        public const int WS_EX_LAYERED = 0x00080000;
        public const int WS_EX_TRANSPARENT = 0x00000020;
        public const int WS_EX_TOOLWINDOW = 0x00000080;
        public const int WS_EX_NOACTIVATE = 0x08000000;
        public const int ULW_ALPHA = 0x00000002;
        public const byte AC_SRC_ALPHA = 0x01;
        public const int WH_KEYBOARD_LL = 13;
        public const int WM_KEYDOWN = 0x0100;
        public const int WM_SYSKEYDOWN = 0x0104;

        [StructLayout(LayoutKind.Sequential)]
        public struct POINT { public int X; public int Y; }

        [StructLayout(LayoutKind.Sequential)]
        public struct SIZE { public int CX; public int CY; }

        [StructLayout(LayoutKind.Sequential, Pack = 1)]
        public struct BLENDFUNCTION
        {
            public byte BlendOp;
            public byte BlendFlags;
            public byte SourceConstantAlpha;
            public byte AlphaFormat;
        }

        [DllImport("user32.dll")]
        public static extern IntPtr GetDC(IntPtr hWnd);

        [DllImport("user32.dll")]
        public static extern int ReleaseDC(IntPtr hWnd, IntPtr hDC);

        [DllImport("gdi32.dll")]
        public static extern IntPtr CreateCompatibleDC(IntPtr hDC);

        [DllImport("gdi32.dll")]
        public static extern bool DeleteDC(IntPtr hDC);

        [DllImport("gdi32.dll")]
        public static extern IntPtr SelectObject(IntPtr hDC, IntPtr hObject);

        [DllImport("gdi32.dll")]
        public static extern bool DeleteObject(IntPtr hObject);

        [DllImport("user32.dll", SetLastError = true)]
        public static extern bool UpdateLayeredWindow(
            IntPtr hwnd, IntPtr hdcDst, ref POINT pptDst, ref SIZE psize,
            IntPtr hdcSrc, ref POINT pptSrc, int crKey,
            ref BLENDFUNCTION pblend, int dwFlags);

        public delegate IntPtr HookProc(int nCode, IntPtr wParam, IntPtr lParam);

        [DllImport("user32.dll", SetLastError = true)]
        public static extern IntPtr SetWindowsHookEx(int idHook, HookProc lpfn, IntPtr hMod, int threadId);

        [DllImport("user32.dll", SetLastError = true)]
        public static extern bool UnhookWindowsHookEx(IntPtr hook);

        [DllImport("user32.dll")]
        public static extern IntPtr CallNextHookEx(IntPtr hook, int nCode, IntPtr wParam, IntPtr lParam);

        [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
        public static extern IntPtr GetModuleHandle(string name);
    }

    /// <summary>Ловит Esc где угодно: оверлей прозрачный и фокус не держит.</summary>
    class KeyboardHook : IDisposable
    {
        Win32.HookProc proc;
        IntPtr handle;
        public Action OnEscape;

        public KeyboardHook()
        {
            proc = Callback;
            try
            {
                handle = Win32.SetWindowsHookEx(Win32.WH_KEYBOARD_LL, proc,
                    Win32.GetModuleHandle(null), 0);
            }
            catch { handle = IntPtr.Zero; }
        }

        IntPtr Callback(int code, IntPtr wParam, IntPtr lParam)
        {
            try
            {
                if (code >= 0 &&
                    (wParam == (IntPtr)Win32.WM_KEYDOWN || wParam == (IntPtr)Win32.WM_SYSKEYDOWN))
                {
                    int vk = Marshal.ReadInt32(lParam);
                    if (vk == 0x1B && OnEscape != null)
                    {
                        OnEscape();
                    }
                }
            }
            catch { }
            return Win32.CallNextHookEx(handle, code, wParam, lParam);
        }

        public void Dispose()
        {
            if (handle != IntPtr.Zero)
            {
                try { Win32.UnhookWindowsHookEx(handle); }
                catch { }
                handle = IntPtr.Zero;
            }
        }
    }

    // --------------------------------------------------------------- модели

    class Pig
    {
        public float X;
        public float Y;
        public float Speed;
        public float Scale;
        public int Dir;
        public float Leg;
        public float Wander;
        public bool Chaser;
        public string Say = "";
        public DateTime SayUntil = DateTime.MinValue;
        public DateTime NextSay = DateTime.MinValue;
    }

    class Foot
    {
        public PointF Pos;
        public float Angle;
        public DateTime At;
    }

    class PrankApp : ApplicationContext
    {
        readonly PrankSession session;

        public PrankApp(bool test, bool mute, bool keepVolume, int seconds)
        {
            session = new PrankSession(this, test, mute, keepVolume, seconds);
            session.Start();
        }

        public void Quit()
        {
            Trace.Write("ApplicationContext: выход");
            session.Stop();
            ExitThread();
        }
    }

    // -------------------------------------------------------------- сессия

    class PrankSession
    {
        readonly PrankApp app;
        readonly bool test;
        readonly bool mute;
        readonly bool keepVolume;
        readonly int totalSeconds;
        readonly Random rnd = new Random();
        readonly System.Windows.Forms.Timer timer = new System.Windows.Forms.Timer();
        readonly List<Pig> pigs = new List<Pig>();
        readonly List<Foot> feet = new List<Foot>();

        readonly WallpaperGuard wallpaper = new WallpaperGuard();
        readonly VolumeGuard volume = new VolumeGuard();
        readonly string wallpaperPath;

        OverlayForm overlay;
        DialogForm dialog;
        RevealForm revealForm;
        OinkPlayer oinks;
        KeyboardHook hook;

        DateTime phaseStart = DateTime.Now;
        DateTime revealedAt = DateTime.MinValue;
        DateTime nextOink = DateTime.MinValue;
        DateTime nextGlitch = DateTime.MinValue;
        DateTime glitchUntil = DateTime.MinValue;
        DateTime mouseMovedAt = DateTime.MinValue;
        Point lastMouse = new Point(-1, -1);
        Point trailLast = new Point(-1, -1);
        Point dialogBase;

        string toast = "";
        DateTime toastUntil = DateTime.MinValue;
        float glitchX;
        float glitchY;

        float progress = 3f;
        bool reveal;
        bool stopped;
        float k = 1f;
        int screenW;
        int screenH;

        public PrankSession(PrankApp app, bool test, bool mute, bool keepVolume, int seconds)
        {
            this.app = app;
            this.test = test;
            this.mute = mute;
            this.keepVolume = keepVolume;
            totalSeconds = seconds;

            Rectangle bounds = Screen.PrimaryScreen.Bounds;
            screenW = bounds.Width;
            screenH = bounds.Height;
            k = Math.Max(0.72f, Math.Min(screenW / 1920f, screenH / 1080f));

            wallpaperPath = Path.Combine(Trace.Dir, "pig_wallpaper.png");
        }

        public int Width { get { return screenW; } }
        public int Height { get { return screenH; } }
        public bool Reveal { get { return reveal; } }

        public void Start()
        {
            if (!test)
            {
                try
                {
                    Directory.CreateDirectory(Trace.Dir);
                    Bitmap bmp = PigArt.Wallpaper(screenW, screenH, k);
                    bmp.Save(wallpaperPath, ImageFormat.Png);
                    bmp.Dispose();
                    wallpaper.Apply(wallpaperPath);
                    if (!keepVolume) volume.Max();
                    Trace.Write("обои и громкость применены");
                }
                catch (Exception ex)
                {
                    Trace.Write("систему не тронул: " + ex.Message);
                }
            }
            else
            {
                Trace.Write("тестовый режим: систему не трогаю");
            }

            if (!mute)
            {
                oinks = new OinkPlayer(rnd);
                Trace.Write("хрюканье готово: " + oinks.Count + " файлов");
            }

            overlay = new OverlayForm(this);
            dialog = new DialogForm(this);
            dialogBase = new Point(
                (screenW - dialog.Width) / 2,
                (int)(screenH * 0.5f - dialog.Height / 2f));

            hook = new KeyboardHook();
            hook.OnEscape = OnEscape;

            overlay.Show();
            dialog.Show();
            dialog.BringToFront();

            ResetPigs();
            nextOink = DateTime.Now.AddMilliseconds(650);
            nextGlitch = DateTime.Now.AddSeconds(2.5);

            timer.Interval = 33;
            timer.Tick += Tick;
            timer.Start();
            Render();
        }

        public void Stop()
        {
            if (stopped) return;
            stopped = true;
            timer.Stop();
            if (oinks != null) { oinks.Dispose(); oinks = null; }
            if (hook != null) { hook.Dispose(); hook = null; }
            if (!test)
            {
                wallpaper.Restore();
                volume.Restore();
            }
            if (overlay != null) { overlay.Close(); overlay.Dispose(); overlay = null; }
            if (dialog != null)
            {
                dialog.AllowClose = true;
                dialog.Close();
                dialog.Dispose();
                dialog = null;
            }
            if (revealForm != null)
            {
                revealForm.AllowClose = true;
                revealForm.Close();
                revealForm.Dispose();
                revealForm = null;
            }
        }

        // ---------------------------------------------------------- цикл

        void Tick(object sender, EventArgs e)
        {
            DateTime now = DateTime.Now;

            if (reveal)
            {
                if (test && revealForm != null && (now - revealedAt).TotalSeconds >= 7)
                {
                    Trace.Write("тест: автозакрытие через " +
                        (int)(now - revealedAt).TotalSeconds + " с после финала");
                    app.Quit();
                }
                return;
            }

            if ((now - phaseStart).TotalSeconds >= totalSeconds)
            {
                Finish();
                return;
            }

            progress += (float)(rnd.NextDouble() * 0.25);
            if (progress > 9.4f) progress = 2.2f + (float)rnd.NextDouble() * 2f;

            TrackMouse(now);

            if (!mute && oinks != null && now >= nextOink)
            {
                oinks.Play();
                nextOink = now.AddMilliseconds(520 + rnd.Next(1400));
            }

            if (now >= nextGlitch)
            {
                glitchUntil = now.AddMilliseconds(120 + rnd.Next(140));
                nextGlitch = now.AddSeconds(2 + rnd.NextDouble() * 3.5);
                glitchX = (float)(rnd.NextDouble() * 16 - 8) * k;
                glitchY = (float)(rnd.NextDouble() * 10 - 5) * k;
            }

            MovePigs(now);
            DropOldFeet(now);

            if (dialog != null)
            {
                bool glitching = now < glitchUntil;
                dialog.Location = new Point(
                    dialogBase.X + (glitching ? (int)glitchX : 0),
                    dialogBase.Y + (glitching ? (int)glitchY : 0));
                dialog.Invalidate();
            }
            Render();
        }

        void Render()
        {
            if (overlay != null) overlay.Render();
        }

        void TrackMouse(DateTime now)
        {
            Point mouse = Cursor.Position;

            if (lastMouse.X < 0)
            {
                lastMouse = mouse;
                trailLast = mouse;
                return;
            }

            int dx = mouse.X - lastMouse.X;
            int dy = mouse.Y - lastMouse.Y;
            if (Math.Abs(dx) + Math.Abs(dy) < 3) return;

            lastMouse = mouse;
            mouseMovedAt = now;

            float tdx = mouse.X - trailLast.X;
            float tdy = mouse.Y - trailLast.Y;
            if (tdx * tdx + tdy * tdy > 30 * 30)
            {
                var foot = new Foot();
                foot.Pos = new PointF(mouse.X + (float)(rnd.NextDouble() * 14 - 7),
                                      mouse.Y + (float)(rnd.NextDouble() * 14 - 7));
                foot.Angle = (float)Math.Atan2(tdy, tdx);
                foot.At = now;
                feet.Add(foot);
                trailLast = mouse;

                if (feet.Count > 90) feet.RemoveAt(0);
            }
        }

        void DropOldFeet(DateTime now)
        {
            while (feet.Count > 0 && (now - feet[0].At).TotalSeconds > 3.2)
            {
                feet.RemoveAt(0);
            }
        }

        // ---------------------------------------------------------- свиньи

        void ResetPigs()
        {
            pigs.Clear();
            feet.Clear();

            for (int i = 0; i < 8; i++)
            {
                var p = new Pig();
                p.Scale = (0.50f + (float)rnd.NextDouble() * 0.55f) * k;
                p.Y = screenH * (0.58f + (float)rnd.NextDouble() * 0.34f);
                p.Dir = rnd.Next(2) == 0 ? 1 : -1;
                p.Speed = (70 + (float)rnd.NextDouble() * 150) * k;
                p.X = p.Dir > 0
                    ? (float)rnd.NextDouble() * screenW * 0.8f - 200 * p.Scale
                    : screenW - (float)rnd.NextDouble() * screenW * 0.8f + 200 * p.Scale;
                p.Leg = (float)rnd.NextDouble() * 6.28f;
                p.Wander = (float)rnd.NextDouble() * 6.28f;
                p.NextSay = DateTime.Now.AddSeconds(1 + rnd.NextDouble() * 6);
                pigs.Add(p);
            }

            var chaser = new Pig();
            chaser.Chaser = true;
            chaser.Scale = 0.62f * k;
            chaser.Speed = 280 * k;
            chaser.Dir = 1;
            chaser.X = -200;
            chaser.Y = screenH * 0.5f;
            chaser.NextSay = DateTime.Now.AddSeconds(2);
            pigs.Add(chaser);
        }

        void MovePigs(DateTime now)
        {
            bool mouseRecently = (now - mouseMovedAt).TotalMilliseconds < 1600;
            string[] phrases = { "хрю", "хрю-хрю", "ХРЮ!", "хрю?", "хрю :3" };

            for (int i = 0; i < pigs.Count; i++)
            {
                Pig p = pigs[i];
                if (p.Chaser)
                {
                    float targetX;
                    float targetY;
                    if (mouseRecently)
                    {
                        targetX = lastMouse.X + 10 * k;
                        targetY = lastMouse.Y + 8 * k;
                    }
                    else
                    {
                        p.Wander += 0.03f;
                        targetX = screenW * 0.5f + (float)Math.Sin(p.Wander) * screenW * 0.4f;
                        targetY = screenH * 0.6f + (float)Math.Cos(p.Wander * 1.7) * 120 * k;
                    }

                    float dx = targetX - p.X;
                    float dy = targetY - p.Y;
                    float dist = (float)Math.Sqrt(dx * dx + dy * dy);
                    float step = p.Speed * 0.016f;
                    if (dist > 1)
                    {
                        p.X += dx / dist * Math.Min(step, dist);
                        p.Y += dy / dist * Math.Min(step, dist);
                        p.Dir = dx >= 0 ? 1 : -1;
                    }
                    p.Leg += 0.35f;
                }
                else
                {
                    p.X += p.Dir * p.Speed * 0.016f;
                    p.Leg += p.Dir * 0.30f;
                    if (p.Dir > 0 && p.X > screenW + 220 * p.Scale) p.X = -220 * p.Scale;
                    if (p.Dir < 0 && p.X < -220 * p.Scale) p.X = screenW + 220 * p.Scale;
                }

                if (now >= p.NextSay)
                {
                    p.Say = phrases[rnd.Next(phrases.Length)];
                    p.SayUntil = now.AddMilliseconds(1500 + rnd.Next(900));
                    p.NextSay = now.AddSeconds(2 + rnd.NextDouble() * 6);
                }
            }
        }

        public void SpawnPigs(Point around, int count)
        {
            for (int i = 0; i < count; i++)
            {
                var p = new Pig();
                p.Scale = (0.45f + (float)rnd.NextDouble() * 0.5f) * k;
                p.X = around.X + (float)(rnd.NextDouble() * 260 - 130);
                p.Y = around.Y + (float)(rnd.NextDouble() * 120 - 60);
                p.Dir = rnd.Next(2) == 0 ? 1 : -1;
                p.Speed = (140 + (float)rnd.NextDouble() * 160) * k;
                p.Leg = (float)rnd.NextDouble() * 6.28f;
                p.Wander = (float)rnd.NextDouble() * 6.28f;
                p.Say = "ХРЮ!";
                p.SayUntil = DateTime.Now.AddSeconds(2);
                p.NextSay = DateTime.Now.AddSeconds(3 + rnd.NextDouble() * 4);
                pigs.Add(p);
            }
        }

        // -------------------------------------------------------- действия

        public void OnEscape()
        {
            Trace.Write("нажат Esc");
            if (reveal) app.Quit();
            else Finish();
        }

        public void Finish()
        {
            if (reveal || stopped) return;
            reveal = true;
            revealedAt = DateTime.Now;

            if (overlay != null) overlay.Hide();

            if (!test)
            {
                wallpaper.Restore();
                volume.Restore();
                Trace.Write("обои и громкость возвращены");
            }
            if (oinks != null) oinks.Stop();

            if (revealForm != null)
            {
                revealForm.AllowClose = true;
                revealForm.Close();
                revealForm.Dispose();
            }

            dialog.Hide();
            revealForm = new RevealForm(this, k);
            revealForm.Show();
            revealForm.Activate();
            Trace.Write("показан финал");
        }

        public void Restart()
        {
            if (revealForm != null)
            {
                revealForm.AllowClose = true;
                revealForm.Close();
                revealForm.Dispose();
                revealForm = null;
            }

            reveal = false;
            revealedAt = DateTime.MinValue;
            phaseStart = DateTime.Now;
            progress = 3f;
            toast = "";
            toastUntil = DateTime.MinValue;
            glitchUntil = DateTime.MinValue;
            nextGlitch = DateTime.Now.AddSeconds(2);
            nextOink = DateTime.Now.AddMilliseconds(500);

            if (!test)
            {
                wallpaper.Load(wallpaperPath);
                if (!keepVolume) volume.Max();
            }

            ResetPigs();
            overlay.Show();
            dialog.Show();
            dialog.BringToFront();
            dialog.Invalidate();
            timer.Start();
            Render();
        }

        public void FakeDelete()
        {
            progress = 2.5f + (float)rnd.NextDouble() * 2f;
            ShowToast("Хрю! Удаление отменено.");
            SpawnPigs(new Point(dialog.Left + dialog.Width / 2, dialog.Bottom - (int)(60 * k)), 3);
        }

        public void FakeAccept()
        {
            ShowToast("Свинья довольна.");
            SpawnPigs(new Point(dialog.Left + dialog.Width / 2, dialog.Bottom - (int)(60 * k)), 2);
        }

        void ShowToast(string message)
        {
            toast = message;
            toastUntil = DateTime.Now.AddMilliseconds(1900);
            if (dialog != null) dialog.Invalidate();
        }

        public string Toast
        {
            get { return DateTime.Now <= toastUntil ? toast : ""; }
        }

        public float Progress { get { return progress; } }
        public float K { get { return k; } }
        public bool IsTest { get { return test; } }

        public void Quit()
        {
            Trace.Write("выход по кнопке/финалу");
            app.Quit();
        }

        // ------------------------------------------------------- отрисовка

        public void DrawOverlay(Graphics g)
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.TextRenderingHint = TextRenderingHint.AntiAlias;
            g.InterpolationMode = InterpolationMode.HighQualityBicubic;

            DateTime now = DateTime.Now;
            bool glitch = now < glitchUntil;

            if (glitch) g.TranslateTransform(glitchX, glitchY);

            DrawFeet(g, now);
            DrawPigs(g, now);

            if (glitch)
            {
                g.ResetTransform();
                using (var bar = new SolidBrush(Color.FromArgb(60, 240, 103, 154)))
                {
                    g.FillRectangle(bar, 0, screenH * 0.14f, screenW, 7 * k);
                    g.FillRectangle(bar, 0, screenH * 0.78f, screenW, 4 * k);
                }
                using (var cyan = new SolidBrush(Color.FromArgb(45, 90, 220, 255)))
                {
                    g.FillRectangle(cyan, 0, screenH * 0.14f + 9 * k, screenW, 2.5f * k);
                }
            }
        }

        void DrawFeet(Graphics g, DateTime now)
        {
            for (int i = 0; i < feet.Count; i++)
            {
                Foot f = feet[i];
                float age = (float)(now - f.At).TotalSeconds;
                if (age > 3.2f) continue;
                int alpha = (int)(150 * (1f - age / 3.2f));
                if (alpha <= 0) continue;

                var state = g.Save();
                g.TranslateTransform(f.Pos.X, f.Pos.Y);
                g.RotateTransform(f.Angle * 57.29578f);
                using (var brush = new SolidBrush(Color.FromArgb(alpha, 150, 70, 95)))
                {
                    g.FillEllipse(brush, -7 * k, -4 * k, 10 * k, 8 * k);
                    g.FillEllipse(brush, 5 * k, -4 * k, 10 * k, 8 * k);
                }
                g.Restore(state);
            }
        }

        void DrawPigs(Graphics g, DateTime now)
        {
            for (int i = 0; i < pigs.Count; i++)
            {
                Pig p = pigs[i];
                Color body = p.Chaser
                    ? Color.FromArgb(255, 244, 172, 195)
                    : Color.FromArgb(255, 240, 150, 180);
                PigArt.DrawPig(g, p.X, p.Y, p.Scale, p.Dir, p.Leg, body);

                if (now < p.SayUntil && p.Say.Length > 0)
                {
                    PigArt.DrawBubble(g, p.X, p.Y - 70 * p.Scale, p.Scale, p.Say);
                }
            }
        }
    }

    // --------------------------------------------------------- прозрачный слой

    class OverlayForm : Form
    {
        readonly PrankSession session;
        Bitmap canvas;

        public OverlayForm(PrankSession session)
        {
            this.session = session;

            FormBorderStyle = FormBorderStyle.None;
            StartPosition = FormStartPosition.Manual;
            Bounds = Screen.PrimaryScreen.Bounds;
            TopMost = true;
            ShowInTaskbar = false;
            BackColor = Color.Black;
            DoubleBuffered = true;

            SetStyle(
                ControlStyles.AllPaintingInWmPaint |
                ControlStyles.UserPaint |
                ControlStyles.OptimizedDoubleBuffer, true);

            canvas = new Bitmap(Bounds.Width, Bounds.Height, PixelFormat.Format32bppArgb);
        }

        protected override bool ShowWithoutActivation
        {
            get { return true; }
        }

        protected override CreateParams CreateParams
        {
            get
            {
                CreateParams cp = base.CreateParams;
                // Прозрачный, не забирает клики и фокус.
                cp.ExStyle |= Win32.WS_EX_LAYERED | Win32.WS_EX_TRANSPARENT |
                              Win32.WS_EX_TOOLWINDOW | Win32.WS_EX_NOACTIVATE;
                return cp;
            }
        }

        public void Render()
        {
            if (canvas == null || !Visible) return;

            using (Graphics g = Graphics.FromImage(canvas))
            {
                g.Clear(Color.Transparent);
                session.DrawOverlay(g);
            }

            IntPtr screenDc = Win32.GetDC(IntPtr.Zero);
            IntPtr memDc = Win32.CreateCompatibleDC(screenDc);
            IntPtr hBitmap = canvas.GetHbitmap(Color.FromArgb(0));
            IntPtr oldBitmap = Win32.SelectObject(memDc, hBitmap);

            var size = new Win32.SIZE();
            size.CX = canvas.Width;
            size.CY = canvas.Height;
            var src = new Win32.POINT();
            var top = new Win32.POINT();
            top.X = Left;
            top.Y = Top;
            var blend = new Win32.BLENDFUNCTION();
            blend.BlendOp = 0;
            blend.BlendFlags = 0;
            blend.SourceConstantAlpha = 255;
            blend.AlphaFormat = Win32.AC_SRC_ALPHA;

            Win32.UpdateLayeredWindow(
                Handle, screenDc, ref top, ref size, memDc, ref src, 0,
                ref blend, Win32.ULW_ALPHA);

            Win32.SelectObject(memDc, oldBitmap);
            Win32.DeleteObject(hBitmap);
            Win32.DeleteDC(memDc);
            Win32.ReleaseDC(IntPtr.Zero, screenDc);
        }

        protected override void Dispose(bool disposing)
        {
            if (disposing && canvas != null)
            {
                canvas.Dispose();
                canvas = null;
            }
            base.Dispose(disposing);
        }
    }

    // ------------------------------------------------------- фейковый диалог

    class DialogForm : Form
    {
        readonly PrankSession session;
        readonly float k;
        public bool AllowClose;

        RectangleF btnDelete;
        RectangleF btnAccept;
        bool hoverDelete;
        bool hoverAccept;

        Font fTitle;
        Font fSub;
        Font fBody;
        Font fSmall;
        Font fBold;

        public DialogForm(PrankSession session)
        {
            this.session = session;
            k = session.K;

            int w = (int)Math.Min(session.Width * 0.5f, 700 * k);
            int h = (int)Math.Min(session.Height * 0.55f, 480 * k);

            Text = "Система";
            FormBorderStyle = FormBorderStyle.None;
            StartPosition = FormStartPosition.Manual;
            Size = new Size(w, h);
            TopMost = true;
            ShowInTaskbar = false;
            BackColor = Color.FromArgb(32, 24, 30);
            DoubleBuffered = true;
            KeyPreview = true;

            SetStyle(
                ControlStyles.AllPaintingInWmPaint |
                ControlStyles.UserPaint |
                ControlStyles.OptimizedDoubleBuffer, true);

            using (GraphicsPath path = Ui.Round(new RectangleF(0, 0, w, h), 22 * k))
            {
                Region = new Region(path);
            }

            fTitle = new Font("Segoe UI", 22f * k, FontStyle.Bold);
            fSub = new Font("Segoe UI", 12f * k, FontStyle.Regular);
            fBody = new Font("Segoe UI", 13f * k, FontStyle.Regular);
            fSmall = new Font("Segoe UI", 10f * k, FontStyle.Regular);
            fBold = new Font("Segoe UI", 13f * k, FontStyle.Bold);

            MouseMove += OnHover;
            MouseUp += OnClick;
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            Graphics g = e.Graphics;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.TextRenderingHint = TextRenderingHint.ClearTypeGridFit;

            float w = ClientSize.Width;
            float h = ClientSize.Height;
            float pad = 28 * k;

            using (var border = new Pen(Color.FromArgb(70, 240, 103, 154), 1.5f))
            using (GraphicsPath path = Ui.Round(new RectangleF(1, 1, w - 2, h - 2), 21 * k))
            {
                g.DrawPath(border, path);
            }

            PigArt.DrawPigFace(g, pad + 30 * k, pad + 30 * k, 26 * k,
                Color.FromArgb(255, 240, 165, 190));

            using (var white = new SolidBrush(Color.FromArgb(245, 248, 249, 252)))
            using (var pink = new SolidBrush(Color.FromArgb(255, 240, 103, 154)))
            using (var light = new SolidBrush(Color.FromArgb(225, 236, 232, 240)))
            using (var dim = new SolidBrush(Color.FromArgb(190, 196, 192, 204)))
            {
                g.DrawString("Система", fTitle, white,
                    new PointF(pad + 70 * k, pad + 2 * k));
                g.DrawString("ХРЮ-ЧЕРВЬ 2.0", fSub, pink,
                    new PointF(pad + 72 * k, pad + 48 * k));

                string[] lines =
                {
                    "Найдено 1 337 заражённых файлов.",
                    "Обои заменены на свинку.",
                    "Уровень хрюканья: 100%"
                };
                float y = pad + 104 * k;
                for (int i = 0; i < lines.Length; i++)
                {
                    g.DrawString(lines[i], fBody, light, new PointF(pad, y));
                    y += 27 * k;
                }

                g.DrawString("Лечение недоступно.", fBody, dim, new PointF(pad, y + 18 * k));
                g.DrawString("Попытка удаления: " + (int)session.Progress + "%",
                    fBody, dim, new PointF(pad, y + 48 * k));

                float barY = y + 84 * k;
                float barW = w - pad * 2;
                using (var track = Ui.Round(new RectangleF(pad, barY, barW, 10 * k), 5 * k))
                using (var trackBrush = new SolidBrush(Color.FromArgb(65, 255, 255, 255)))
                {
                    g.FillPath(trackBrush, track);
                }
                using (var fill = Ui.Round(new RectangleF(pad, barY, barW * (session.Progress / 100f), 10 * k), 5 * k))
                using (var fillBrush = new SolidBrush(Color.FromArgb(255, 240, 103, 154)))
                {
                    g.FillPath(fillBrush, fill);
                }

                string toast = session.Toast;
                if (!string.IsNullOrEmpty(toast))
                {
                    using (var center = new StringFormat())
                    {
                        center.Alignment = StringAlignment.Center;
                        center.LineAlignment = StringAlignment.Center;
                        using (var toastBrush = new SolidBrush(Color.FromArgb(255, 255, 214, 228)))
                        {
                            g.DrawString(toast, fSmall, toastBrush,
                                new RectangleF(pad, h - 152 * k, w - pad * 2, 30 * k), center);
                        }
                    }
                }
            }

            float bw = (w - pad * 2 - 14 * k) / 2f;
            float bh = 52 * k;
            float by = h - pad - bh;
            btnDelete = new RectangleF(pad, by, bw, bh);
            btnAccept = new RectangleF(pad + bw + 14 * k, by, bw, bh);

            DrawButton(g, btnDelete, "Удалить", true, hoverDelete);
            DrawButton(g, btnAccept, "Смириться", false, hoverAccept);
        }

        void DrawButton(Graphics g, RectangleF rect, string label, bool primary, bool hover)
        {
            Color fill = primary
                ? (hover ? Color.FromArgb(255, 255, 130, 175) : Color.FromArgb(255, 240, 103, 154))
                : (hover ? Color.FromArgb(70, 255, 255, 255) : Color.FromArgb(35, 255, 255, 255));
            Color text = primary ? Color.FromArgb(255, 30, 20, 26) : Color.FromArgb(255, 244, 245, 248);

            using (GraphicsPath path = Ui.Round(rect, rect.Height / 2f))
            using (var brush = new SolidBrush(fill))
            {
                g.FillPath(brush, path);
                if (!primary)
                {
                    using (var pen = new Pen(Color.FromArgb(120, 255, 255, 255), 1.4f))
                    {
                        g.DrawPath(pen, path);
                    }
                }
            }

            using (var brush = new SolidBrush(text))
            using (var center = new StringFormat())
            {
                center.Alignment = StringAlignment.Center;
                center.LineAlignment = StringAlignment.Center;
                g.DrawString(label, fBold, brush, rect, center);
            }
        }

        void OnHover(object sender, MouseEventArgs e)
        {
            hoverDelete = btnDelete.Contains(e.Location);
            hoverAccept = btnAccept.Contains(e.Location);
            Cursor = hoverDelete || hoverAccept ? Cursors.Hand : Cursors.Default;
            Invalidate();
        }

        void OnClick(object sender, MouseEventArgs e)
        {
            if (btnDelete.Contains(e.Location)) session.FakeDelete();
            else if (btnAccept.Contains(e.Location)) session.FakeAccept();
        }

        protected override void OnFormClosing(FormClosingEventArgs e)
        {
            // Alt+F4 не должен просто так выключать пранк.
            if (!AllowClose && e.CloseReason == CloseReason.UserClosing && !session.Reveal)
            {
                e.Cancel = true;
                session.FakeDelete();
                return;
            }
            base.OnFormClosing(e);
        }

        protected override void Dispose(bool disposing)
        {
            if (disposing)
            {
                if (fTitle != null) fTitle.Dispose();
                if (fSub != null) fSub.Dispose();
                if (fBody != null) fBody.Dispose();
                if (fSmall != null) fSmall.Dispose();
                if (fBold != null) fBold.Dispose();
            }
            base.Dispose(disposing);
        }
    }

    // ------------------------------------------------------------- финал

    class RevealForm : Form
    {
        readonly PrankSession session;
        readonly float k;
        public bool AllowClose;

        RectangleF btnClose;
        RectangleF btnAgain;
        bool hoverClose;
        bool hoverAgain;

        Font fTitle;
        Font fBody;
        Font fSmall;
        Font fBold;

        public RevealForm(PrankSession session, float k)
        {
            this.session = session;
            this.k = k;

            int w = (int)Math.Min(session.Width * 0.62f, 780 * k);
            int h = (int)Math.Min(session.Height * 0.74f, 620 * k);

            Text = "Хрю-вирус";
            FormBorderStyle = FormBorderStyle.None;
            StartPosition = FormStartPosition.CenterScreen;
            Size = new Size(w, h);
            TopMost = true;
            ShowInTaskbar = false;
            BackColor = Color.FromArgb(30, 26, 33);
            DoubleBuffered = true;
            KeyPreview = true;

            SetStyle(
                ControlStyles.AllPaintingInWmPaint |
                ControlStyles.UserPaint |
                ControlStyles.OptimizedDoubleBuffer, true);

            using (GraphicsPath path = Ui.Round(new RectangleF(0, 0, w, h), 26 * k))
            {
                Region = new Region(path);
            }

            fTitle = new Font("Segoe UI", 26f * k, FontStyle.Bold);
            fBody = new Font("Segoe UI", 13.5f * k, FontStyle.Regular);
            fSmall = new Font("Segoe UI", 10.5f * k, FontStyle.Regular);
            fBold = new Font("Segoe UI", 13f * k, FontStyle.Bold);

            MouseMove += OnHover;
            MouseUp += OnClick;
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            Graphics g = e.Graphics;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.TextRenderingHint = TextRenderingHint.ClearTypeGridFit;

            float w = ClientSize.Width;
            float h = ClientSize.Height;

            using (var border = new Pen(Color.FromArgb(70, 240, 103, 154), 1.5f))
            using (GraphicsPath path = Ui.Round(new RectangleF(1, 1, w - 2, h - 2), 25 * k))
            {
                g.DrawPath(border, path);
            }

            PigArt.DrawPigFace(g, w / 2f, 86 * k, 54 * k,
                Color.FromArgb(255, 240, 165, 190));

            using (var center = new StringFormat())
            {
                center.Alignment = StringAlignment.Center;
                center.LineAlignment = StringAlignment.Near;

                using (var brush = new SolidBrush(Color.FromArgb(255, 255, 214, 228)))
                {
                    g.DrawString("ХРЮ! ЭТО ШУТКА", fTitle, brush,
                        new RectangleF(0, 150 * k, w, 60 * k), center);
                }

                using (var brush = new SolidBrush(Color.FromArgb(230, 244, 245, 248)))
                {
                    string text =
                        "Компьютер не заражён. Это розыгрыш.\n\n" +
                        "Я просто хрюкал, поставил свинку на обои\n" +
                        "и немного побегал по рабочему столу.\n\n" +
                        "Обои и громкость уже вернул на место.\n" +
                        "Ничего не удалено и никуда не отправлено.";
                    g.DrawString(text, fBody, brush,
                        new RectangleF(40 * k, 214 * k, w - 80 * k, h - 300 * k), center);
                }
            }

            float bw = 210 * k;
            float bh = 54 * k;
            float by = h - 88 * k;

            btnClose = new RectangleF(w / 2f - bw - 10 * k, by, bw, bh);
            btnAgain = new RectangleF(w / 2f + 10 * k, by, bw, bh);

            DrawButton(g, btnClose, "Закрыть", true, hoverClose);
            DrawButton(g, btnAgain, "Ещё раз", false, hoverAgain);

            using (var brush = new SolidBrush(Color.FromArgb(150, 190, 195, 205)))
            using (var center = new StringFormat())
            {
                center.Alignment = StringAlignment.Center;
                g.DrawString("Esc — выйти в любой момент", fSmall, brush,
                    new RectangleF(0, h - 28 * k, w, 22 * k), center);
            }
        }

        void DrawButton(Graphics g, RectangleF rect, string label, bool primary, bool hover)
        {
            Color fill = primary
                ? (hover ? Color.FromArgb(255, 255, 130, 175) : Color.FromArgb(255, 240, 103, 154))
                : (hover ? Color.FromArgb(70, 255, 255, 255) : Color.FromArgb(35, 255, 255, 255));
            Color text = primary ? Color.FromArgb(255, 30, 20, 26) : Color.FromArgb(255, 244, 245, 248);

            using (GraphicsPath path = Ui.Round(rect, rect.Height / 2f))
            using (var brush = new SolidBrush(fill))
            {
                g.FillPath(brush, path);
                if (!primary)
                {
                    using (var pen = new Pen(Color.FromArgb(120, 255, 255, 255), 1.4f))
                    {
                        g.DrawPath(pen, path);
                    }
                }
            }

            using (var brush = new SolidBrush(text))
            using (var center = new StringFormat())
            {
                center.Alignment = StringAlignment.Center;
                center.LineAlignment = StringAlignment.Center;
                g.DrawString(label, fBold, brush, rect, center);
            }
        }

        void OnHover(object sender, MouseEventArgs e)
        {
            hoverClose = btnClose.Contains(e.Location);
            hoverAgain = btnAgain.Contains(e.Location);
            Cursor = hoverClose || hoverAgain ? Cursors.Hand : Cursors.Default;
            Invalidate();
        }

        void OnClick(object sender, MouseEventArgs e)
        {
            if (btnClose.Contains(e.Location)) session.Quit();
            else if (btnAgain.Contains(e.Location)) session.Restart();
        }

        protected override void OnKeyDown(KeyEventArgs e)
        {
            if (e.KeyCode == Keys.Escape) session.Quit();
            base.OnKeyDown(e);
        }

        protected override void OnFormClosing(FormClosingEventArgs e)
        {
            if (!AllowClose && e.CloseReason == CloseReason.UserClosing)
            {
                e.Cancel = true;
                session.Quit();
                return;
            }
            base.OnFormClosing(e);
        }

        protected override void Dispose(bool disposing)
        {
            if (disposing)
            {
                if (fTitle != null) fTitle.Dispose();
                if (fBody != null) fBody.Dispose();
                if (fSmall != null) fSmall.Dispose();
                if (fBold != null) fBold.Dispose();
            }
            base.Dispose(disposing);
        }
    }

    /// <summary>Встроенные файлы: фото свиньи и настоящие хрюки с Wikimedia Commons.</summary>
    static class Embeds
    {
        public static byte[] Read(string name)
        {
            try
            {
                Assembly assembly = Assembly.GetExecutingAssembly();
                using (Stream stream = assembly.GetManifestResourceStream("HryuPc." + name))
                {
                    if (stream == null) return null;
                    var buffer = new byte[stream.Length];
                    int read = 0;
                    while (read < buffer.Length)
                    {
                        int chunk = stream.Read(buffer, read, buffer.Length - read);
                        if (chunk <= 0) break;
                        read += chunk;
                    }
                    return buffer;
                }
            }
            catch (Exception ex)
            {
                Trace.Write("ресурс " + name + " не прочитан: " + ex.Message);
                return null;
            }
        }

        public static Bitmap Image(string name)
        {
            byte[] bytes = Read(name);
            if (bytes == null) return null;
            try
            {
                using (var ms = new MemoryStream(bytes))
                {
                    // Копируем в свой Bitmap, чтобы не держать поток открытым.
                    using (var loaded = new Bitmap(ms))
                    {
                        return new Bitmap(loaded);
                    }
                }
            }
            catch (Exception ex)
            {
                Trace.Write("картинка " + name + " не открылась: " + ex.Message);
                return null;
            }
        }
    }

    // --------------------------------------------------------------- арт

    static class PigArt
    {
        public static GraphicsPath Round(RectangleF r, float radius)
        {
            var path = new GraphicsPath();
            float d = Math.Max(2, radius * 2);
            if (d > r.Width) d = r.Width;
            if (d > r.Height) d = r.Height;
            path.AddArc(r.X, r.Y, d, d, 180, 90);
            path.AddArc(r.Right - d, r.Y, d, d, 270, 90);
            path.AddArc(r.Right - d, r.Bottom - d, d, d, 0, 90);
            path.AddArc(r.X, r.Bottom - d, d, d, 90, 90);
            path.CloseFigure();
            return path;
        }

        public static void DrawPig(Graphics g, float x, float y, float s, int dir, float leg, Color body)
        {
            var state = g.Save();
            g.TranslateTransform(x, y);
            if (dir < 0) g.ScaleTransform(-1, 1);

            using (var shadow = new SolidBrush(Color.FromArgb(55, 90, 30, 55)))
            {
                g.FillEllipse(shadow, -66 * s, 44 * s, 150 * s, 22 * s);
            }

            float legSwing = (float)Math.Sin(leg) * 6f * s;

            using (var dark = new SolidBrush(Color.FromArgb(255, 210, 110, 145)))
            using (var brush = new SolidBrush(body))
            using (var white = new SolidBrush(Color.FromArgb(255, 255, 240, 245)))
            using (var black = new SolidBrush(Color.FromArgb(255, 70, 35, 50)))
            using (var earBrush = new SolidBrush(Color.FromArgb(255, 228, 130, 165)))
            using (var line = new Pen(Color.FromArgb(190, 150, 55, 85), Math.Max(1.1f, 2.2f * s)))
            {
                for (int i = 0; i < 2; i++)
                {
                    float lx = -34 * s + i * 54 * s;
                    float swing = i == 0 ? legSwing : -legSwing;
                    g.FillRectangle(dark, lx, 20 * s + swing, 12 * s, 26 * s);
                    g.FillRectangle(dark, lx + 20 * s, 20 * s - swing, 12 * s, 26 * s);
                }

                g.FillEllipse(brush, -62 * s, -30 * s, 118 * s, 66 * s);
                g.DrawEllipse(line, -62 * s, -30 * s, 118 * s, 66 * s);

                using (var pen = new Pen(dark, 4 * s))
                {
                    pen.StartCap = LineCap.Round;
                    pen.EndCap = LineCap.Round;
                    g.DrawArc(pen, -82 * s, -22 * s, 24 * s, 24 * s, 100, 240);
                }

                g.FillEllipse(brush, 36 * s, -38 * s, 64 * s, 60 * s);
                g.DrawEllipse(line, 36 * s, -38 * s, 64 * s, 60 * s);

                var ear = new PointF[]
                {
                    new PointF(46 * s, -34 * s),
                    new PointF(58 * s, -54 * s),
                    new PointF(68 * s, -34 * s)
                };
                g.FillPolygon(earBrush, ear);
                g.DrawPolygon(line, ear);

                var ear2 = new PointF[]
                {
                    new PointF(74 * s, -34 * s),
                    new PointF(86 * s, -56 * s),
                    new PointF(94 * s, -30 * s)
                };
                g.FillPolygon(earBrush, ear2);
                g.DrawPolygon(line, ear2);

                g.FillEllipse(dark, 82 * s, -16 * s, 26 * s, 20 * s);
                g.FillEllipse(black, 88 * s, -11 * s, 4 * s, 5 * s);
                g.FillEllipse(black, 97 * s, -11 * s, 4 * s, 5 * s);

                g.FillEllipse(white, 70 * s, -28 * s, 9 * s, 9 * s);
                g.FillEllipse(black, 73 * s, -25 * s, 4 * s, 4 * s);
            }

            g.Restore(state);
        }

        public static void DrawPigFace(Graphics g, float cx, float cy, float r, Color body)
        {
            using (var brush = new SolidBrush(body))
            using (var dark = new SolidBrush(Color.FromArgb(255, 220, 120, 150)))
            using (var black = new SolidBrush(Color.FromArgb(255, 90, 40, 55)))
            using (var ear = new SolidBrush(Color.FromArgb(255, 228, 130, 165)))
            {
                g.FillEllipse(ear, cx - r * 0.95f, cy - r * 1.15f, r * 0.75f, r * 0.7f);
                g.FillEllipse(ear, cx + r * 0.2f, cy - r * 1.15f, r * 0.75f, r * 0.7f);
                g.FillEllipse(brush, cx - r, cy - r, r * 2, r * 2);
                g.FillEllipse(dark, cx - r * 0.34f, cy + r * 0.05f, r * 0.68f, r * 0.5f);
                g.FillEllipse(black, cx - r * 0.15f, cy + r * 0.2f, r * 0.1f, r * 0.14f);
                g.FillEllipse(black, cx + r * 0.05f, cy + r * 0.2f, r * 0.1f, r * 0.14f);
                g.FillEllipse(black, cx - r * 0.42f, cy - r * 0.28f, r * 0.15f, r * 0.15f);
                g.FillEllipse(black, cx + r * 0.27f, cy - r * 0.28f, r * 0.15f, r * 0.15f);
            }
        }

        public static void DrawBubble(Graphics g, float x, float y, float s, string text)
        {
            using (var font = new Font("Segoe UI", Math.Max(8f, 13f * s), FontStyle.Bold))
            using (var center = new StringFormat())
            {
                center.Alignment = StringAlignment.Center;
                center.LineAlignment = StringAlignment.Center;

                SizeF size = g.MeasureString(text, font);
                float bw = size.Width + 20 * s;
                float bh = size.Height + 8 * s;
                var rect = new RectangleF(x - bw / 2f, y - bh, bw, bh);

                using (GraphicsPath path = Round(rect, bh / 2f))
                using (var brush = new SolidBrush(Color.FromArgb(235, 255, 246, 250)))
                {
                    g.FillPath(brush, path);
                }
                using (var tail = new SolidBrush(Color.FromArgb(235, 255, 246, 250)))
                {
                    g.FillPolygon(tail, new PointF[]
                    {
                        new PointF(x - 6 * s, y - 2 * s),
                        new PointF(x + 6 * s, y - 2 * s),
                        new PointF(x, y + 10 * s)
                    });
                }
                using (var ink = new SolidBrush(Color.FromArgb(255, 120, 40, 70)))
                {
                    g.DrawString(text, font, ink, rect, center);
                }
            }
        }

        public static Bitmap Wallpaper(int w, int h, float k)
        {
            Bitmap photo = Embeds.Image("pig.jpg");
            if (photo != null)
            {
                return PhotoWallpaper(photo, w, h, k);
            }

            // Запасной вариант, если ресурс не встроился: рисуем свинку кодом.
            return DrawnWallpaper(w, h, k);
        }

        static Bitmap PhotoWallpaper(Bitmap photo, int w, int h, float k)
        {
            var bmp = new Bitmap(w, h);
            using (Graphics g = Graphics.FromImage(bmp))
            {
                g.SmoothingMode = SmoothingMode.AntiAlias;
                g.TextRenderingHint = TextRenderingHint.AntiAlias;
                g.InterpolationMode = InterpolationMode.HighQualityBicubic;
                g.PixelOffsetMode = PixelOffsetMode.HighQuality;

                // Вписываем фото по принципу «заполнить экран», лишнее обрезаем.
                float scale = Math.Max((float)w / photo.Width, (float)h / photo.Height);
                float dw = photo.Width * scale;
                float dh = photo.Height * scale;
                float dx = (w - dw) / 2f;
                float dy = (h - dh) / 2f;
                g.DrawImage(photo, dx, dy, dw, dh);

                // Лёгкая розовая вуаль, чтобы обои выглядели «пранковые».
                using (var veil = new SolidBrush(Color.FromArgb(30, 255, 120, 170)))
                {
                    g.FillRectangle(veil, 0, 0, w, h);
                }

                // Затемнение по краям, чтобы иконки читались.
                using (var vignette = new GraphicsPath())
                {
                    vignette.AddEllipse(-w * 0.25f, -h * 0.35f, w * 1.5f, h * 1.7f);
                    using (var path = new Region(new Rectangle(0, 0, w, h)))
                    {
                        path.Exclude(vignette);
                        using (var dark = new SolidBrush(Color.FromArgb(70, 40, 10, 30)))
                        {
                            g.FillRegion(dark, path);
                        }
                    }
                }

                using (var shade = new LinearGradientBrush(
                    new Rectangle(0, (int)(h * 0.72f), w, (int)(h * 0.28f)),
                    Color.FromArgb(0, 30, 8, 20),
                    Color.FromArgb(165, 30, 8, 20),
                    90f))
                {
                    g.FillRectangle(shade, 0, h * 0.72f, w, h * 0.28f);
                }

                using (var ink = new SolidBrush(Color.FromArgb(235, 255, 240, 246)))
                using (var big = new Font("Segoe UI", 46 * k, FontStyle.Bold))
                {
                    g.DrawString("ХРЮ", big, ink, new PointF(w * 0.05f, h * 0.83f));
                }

                using (var ink = new SolidBrush(Color.FromArgb(200, 255, 214, 228)))
                using (var small = new Font("Segoe UI", 14 * k, FontStyle.Bold))
                {
                    g.DrawString("свинка уже здесь", small, ink, new PointF(w * 0.055f, h * 0.80f));
                }
            }
            return bmp;
        }

        static Bitmap DrawnWallpaper(int w, int h, float k)
        {
            var bmp = new Bitmap(w, h);
            using (Graphics g = Graphics.FromImage(bmp))
            {
                g.SmoothingMode = SmoothingMode.AntiAlias;
                g.TextRenderingHint = TextRenderingHint.AntiAlias;

                using (var sky = new LinearGradientBrush(
                    new Rectangle(0, 0, w, h),
                    Color.FromArgb(255, 255, 226, 236),
                    Color.FromArgb(255, 244, 160, 190),
                    40f))
                {
                    g.FillRectangle(sky, 0, 0, w, h);
                }

                using (var sun = new SolidBrush(Color.FromArgb(90, 255, 255, 255)))
                {
                    g.FillEllipse(sun, w * 0.72f, h * 0.08f, 190 * k, 190 * k);
                }

                using (var cloud = new SolidBrush(Color.FromArgb(120, 255, 255, 255)))
                {
                    DrawCloud(g, cloud, w * 0.10f, h * 0.10f, 1.4f * k);
                    DrawCloud(g, cloud, w * 0.44f, h * 0.05f, 1.0f * k);
                    DrawCloud(g, cloud, w * 0.62f, h * 0.16f, 0.8f * k);
                }

                using (var hill = new SolidBrush(Color.FromArgb(255, 226, 137, 173)))
                {
                    g.FillEllipse(hill, -w * 0.15f, h * 0.48f, w * 0.8f, h * 0.45f);
                    g.FillEllipse(hill, w * 0.35f, h * 0.44f, w * 0.8f, h * 0.5f);
                }

                using (var ground = new LinearGradientBrush(
                    new Rectangle(0, (int)(h * 0.62f), w, (int)(h * 0.4f)),
                    Color.FromArgb(255, 196, 132, 163),
                    Color.FromArgb(255, 158, 94, 126),
                    90f))
                {
                    g.FillRectangle(ground, 0, h * 0.70f, w, h * 0.30f);
                }

                using (var grass = new Pen(Color.FromArgb(160, 255, 214, 230), 3 * k))
                {
                    for (int i = 0; i < 26; i++)
                    {
                        float gx = (float)(i + 0.5) / 26f * w;
                        float gy = h * 0.70f + 6 * k;
                        g.DrawLine(grass, gx, gy + 16 * k, gx - 9 * k, gy);
                        g.DrawLine(grass, gx, gy + 16 * k, gx + 9 * k, gy);
                    }
                }

                using (var shadow = new SolidBrush(Color.FromArgb(55, 80, 30, 50)))
                {
                    g.FillEllipse(shadow, w * 0.52f - 210 * k, h * 0.815f, 420 * k, 40 * k);
                }

                DrawPig(g, w * 0.52f, h * 0.72f, 2.4f * k, 1, 0.6f,
                    Color.FromArgb(255, 255, 164, 192));

                DrawPig(g, w * 0.80f, h * 0.80f, 1.15f * k, -1, 2.1f,
                    Color.FromArgb(255, 250, 183, 205));

                using (var heart = new SolidBrush(Color.FromArgb(150, 255, 250, 252)))
                {
                    for (int i = 0; i < 12; i++)
                    {
                        float hx = (float)((i * 137) % 100) / 100f * w;
                        float hy = h * 0.16f + (float)((i * 71) % 40) / 100f * h * 0.36f;
                        DrawHeart(g, heart, hx, hy, (5 + i % 4) * k);
                    }
                }

                using (var ink = new SolidBrush(Color.FromArgb(45, 120, 40, 70)))
                using (var big = new Font("Segoe UI", 78 * k, FontStyle.Bold))
                {
                    g.DrawString("ХРЮ", big, ink, new PointF(w * 0.05f, h * 0.85f));
                }

                using (var ink = new SolidBrush(Color.FromArgb(120, 120, 40, 70)))
                using (var small = new Font("Segoe UI", 15 * k, FontStyle.Bold))
                {
                    g.DrawString("свинка уже здесь", small, ink,
                        new PointF(w * 0.06f, h * 0.82f));
                }
            }
            return bmp;
        }

        static void DrawCloud(Graphics g, Brush brush, float x, float y, float s)
        {
            g.FillEllipse(brush, x, y, 130 * s, 60 * s);
            g.FillEllipse(brush, x + 40 * s, y - 22 * s, 90 * s, 70 * s);
            g.FillEllipse(brush, x + 95 * s, y + 4 * s, 80 * s, 54 * s);
        }

        static void DrawHeart(Graphics g, Brush brush, float x, float y, float s)
        {
            using (GraphicsPath path = new GraphicsPath())
            {
                path.AddArc(x - s, y - s, s * 1.4f, s * 1.4f, 140, 220);
                path.AddArc(x + s * 0.1f, y - s, s * 1.4f, s * 1.4f, 180, 220);
                path.AddLine(x + s * 0.9f, y + s * 0.2f, x, y + s * 1.6f);
                path.CloseFigure();
                g.FillPath(brush, path);
            }
        }
    }

    static class Ui
    {
        public static GraphicsPath Round(RectangleF r, float radius)
        {
            return PigArt.Round(r, radius);
        }
    }

    // ------------------------------------------------------------------ звук

    static class OinkSynth
    {
        public const int SampleRate = 22050;

        public static short[] Oink(Random rnd)
        {
            int grunts = 2 + rnd.Next(3);
            int gapSize = (int)(SampleRate * 0.045f);
            short[] gap = new short[gapSize];
            var parts = new List<short[]>(grunts * 2);
            float baseFreq = 190f + (float)rnd.NextDouble() * 150f;
            int total = 0;

            for (int i = 0; i < grunts; i++)
            {
                float dur = 0.10f + (float)rnd.NextDouble() * 0.11f;
                float f0 = baseFreq * (0.88f + (float)rnd.NextDouble() * 0.36f);
                short[] g = Grunt(f0, dur, rnd);
                parts.Add(g);
                total += g.Length;
                if (i < grunts - 1)
                {
                    parts.Add(gap);
                    total += gap.Length;
                }
            }

            var output = new short[total];
            int offset = 0;
            for (int i = 0; i < parts.Count; i++)
            {
                Array.Copy(parts[i], 0, output, offset, parts[i].Length);
                offset += parts[i].Length;
            }

            Normalize(output, 0.82f);
            return output;
        }

        public static short[] Squeal(Random rnd)
        {
            float f0 = 480f + (float)rnd.NextDouble() * 260f;
            short[] main = Grunt(f0, 0.22f + (float)rnd.NextDouble() * 0.12f, rnd);
            Normalize(main, 0.75f);
            return main;
        }

        static void Normalize(short[] data, float level)
        {
            float peak = 0f;
            for (int i = 0; i < data.Length; i++)
            {
                float v = Math.Abs((float)data[i]);
                if (v > peak) peak = v;
            }
            if (peak <= 0f) return;

            float kk = level * 32767f / peak;
            for (int i = 0; i < data.Length; i++)
            {
                int v = (int)(data[i] * kk);
                if (v > 32767) v = 32767;
                if (v < -32768) v = -32768;
                data[i] = (short)v;
            }
        }

        static short[] Grunt(float f0, float duration, Random rnd)
        {
            int n = Math.Max(64, (int)(SampleRate * duration));
            var output = new short[n];

            double phase = 0.0;
            double noiseLp = 0.0;
            double x1 = 0.0, x2 = 0.0, y1 = 0.0, y2 = 0.0;

            double formant = 700.0 + rnd.NextDouble() * 700.0;
            double q = 5.0;
            double w0 = 2.0 * Math.PI * formant / SampleRate;
            double alpha = Math.Sin(w0) / (2.0 * q);
            double b0 = alpha;
            double b2 = -alpha;
            double a0 = 1.0 + alpha;
            double a1 = -2.0 * Math.Cos(w0);
            double a2 = 1.0 - alpha;

            for (int i = 0; i < n; i++)
            {
                double t = (double)i / SampleRate;
                double u = Math.Min(1.0, t / duration);
                if (u < 0) u = 0;

                double pitch = u < 0.18
                    ? 0.80 + 0.40 * (u / 0.18)
                    : 1.20 - 0.50 * ((u - 0.18) / 0.82);
                double f = f0 * pitch * (1.0 + 0.05 * Math.Sin(2.0 * Math.PI * 24.0 * t));

                phase += 2.0 * Math.PI * f / SampleRate;
                phase = phase % (2.0 * Math.PI);

                double saw = Math.Sin(phase) * 0.65
                             + Math.Sin(2.0 * phase) * 0.28
                             + Math.Sin(3.0 * phase) * 0.12;
                double noise = rnd.NextDouble() * 2.0 - 1.0;
                noiseLp = noiseLp * 0.72 + noise * 0.28;

                double x = saw + noiseLp * 0.70;
                double y = (b0 * x + b2 * x2 - a1 * y1 - a2 * y2) / a0;
                x2 = x1;
                x1 = x;
                y2 = y1;
                y1 = y;

                double attack = 0.012;
                double env;
                if (t < attack)
                {
                    env = t / attack;
                }
                else
                {
                    env = Math.Pow(Math.Max(0.0, Math.Min(1.0, 1.0 - (t - attack) / (duration - attack))), 1.6);
                }

                double v = (y * 1.10 + saw * 0.35 + noiseLp * 0.50) * env;
                int sample = (int)(v * 12000.0);
                if (sample > 32767) sample = 32767;
                if (sample < -32768) sample = -32768;
                output[i] = (short)sample;
            }
            return output;
        }
    }

    class OinkPlayer : IDisposable
    {
        readonly List<string> files = new List<string>();
        readonly Random rnd;

        public OinkPlayer(Random random)
        {
            rnd = random;
            try
            {
                Directory.CreateDirectory(Trace.Dir);

                // Настоящие хрюки (Wikimedia Commons, CC): пишем во временную папку,
                // потому что PlaySound умеет играть только файлы.
                string[] names = { "oink1", "oink2", "oink3", "oink4", "oink5", "oink6", "oink7", "oink8" };
                for (int i = 0; i < names.Length; i++)
                {
                    byte[] wav = Embeds.Read(names[i] + ".wav");
                    if (wav == null) continue;
                    string file = Path.Combine(Trace.Dir, names[i] + ".wav");
                    File.WriteAllBytes(file, wav);
                    files.Add(file);
                }

                // Совсем нет записей — синтезируем, чтобы пранк не остался беззвучным.
                if (files.Count == 0)
                {
                    Trace.Write("записи не встроились, синтезирую хрюк");
                    for (int i = 0; i < 4; i++)
                    {
                        string file = Path.Combine(Trace.Dir, "synth" + i + ".wav");
                        File.WriteAllBytes(file, Wav(OinkSynth.Oink(rnd)));
                        files.Add(file);
                    }
                }
            }
            catch (Exception ex)
            {
                Trace.Write("звук не создался: " + ex.Message);
            }
        }

        public int Count
        {
            get { return files.Count; }
        }

        public void Play()
        {
            if (files.Count == 0) return;
            try
            {
                string file = files[rnd.Next(files.Count)];
                PlaySound(file, IntPtr.Zero, 0x00020000 | 0x00000001 | 0x00000002);
            }
            catch (Exception ex)
            {
                Trace.Write("PlaySound: " + ex.Message);
            }
        }

        public void PlayOnly(int index)
        {
            if (index < 0 || index >= files.Count) return;
            try
            {
                PlaySound(files[index], IntPtr.Zero, 0x00020000 | 0x00000001 | 0x00000002);
            }
            catch { }
        }

        public void Stop()
        {
            try { PlaySound(null, IntPtr.Zero, 0); }
            catch { }
        }

        public void Dispose()
        {
            Stop();
            for (int i = 0; i < files.Count; i++)
            {
                try { File.Delete(files[i]); }
                catch { }
            }
            files.Clear();
        }

        static byte[] Wav(short[] data)
        {
            var output = new byte[44 + data.Length * 2];

            Action<int, int> putInt = delegate (int at, int v)
            {
                output[at] = (byte)(v & 0xFF);
                output[at + 1] = (byte)((v >> 8) & 0xFF);
                output[at + 2] = (byte)((v >> 16) & 0xFF);
                output[at + 3] = (byte)((v >> 24) & 0xFF);
            };
            Action<int, int> putShort = delegate (int at, int v)
            {
                output[at] = (byte)(v & 0xFF);
                output[at + 1] = (byte)((v >> 8) & 0xFF);
            };

            output[0] = (byte)'R';
            output[1] = (byte)'I';
            output[2] = (byte)'F';
            output[3] = (byte)'F';
            putInt(4, 36 + data.Length * 2);
            output[8] = (byte)'W';
            output[9] = (byte)'A';
            output[10] = (byte)'V';
            output[11] = (byte)'E';
            output[12] = (byte)'f';
            output[13] = (byte)'m';
            output[14] = (byte)'t';
            output[15] = (byte)' ';
            putInt(16, 16);
            putShort(20, 1);
            putShort(22, 1);
            putInt(24, OinkSynth.SampleRate);
            putInt(28, OinkSynth.SampleRate * 2);
            putShort(32, 2);
            putShort(34, 16);
            output[36] = (byte)'d';
            output[37] = (byte)'a';
            output[38] = (byte)'t';
            output[39] = (byte)'a';
            putInt(40, data.Length * 2);

            int pos = 44;
            for (int i = 0; i < data.Length; i++)
            {
                output[pos] = (byte)(data[i] & 0xFF);
                output[pos + 1] = (byte)((data[i] >> 8) & 0xFF);
                pos += 2;
            }
            return output;
        }

        [DllImport("winmm.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        static extern bool PlaySound(string sound, IntPtr module, uint flags);
    }

    // ------------------------------------------------------------- системное

    class WallpaperGuard
    {
        const int SPI_SETDESKWALLPAPER = 20;
        const int SPIF_UPDATEINIFILE = 1;
        const int SPIF_SENDCHANGE = 2;

        string originalPath;
        string originalStyle;
        string originalTile;
        bool applied;

        static string BackupFile
        {
            get { return Path.Combine(Trace.Dir, "wallpaper_backup.txt"); }
        }

        public void Apply(string path)
        {
            try
            {
                bool haveBackup = File.Exists(BackupFile);
                if (haveBackup)
                {
                    // Прошлый запуск убили и обои остались свинкой: не затираем
                    // настоящие обои, сохранённые в прошлый раз.
                    string[] old = File.ReadAllLines(BackupFile);
                    if (old.Length >= 3)
                    {
                        originalPath = old[0];
                        originalStyle = old[1];
                        originalTile = old[2];
                    }
                    else
                    {
                        haveBackup = false;
                    }
                }

                using (RegistryKey key = Registry.CurrentUser.OpenSubKey(
                    @"Control Panel\Desktop", true))
                {
                    if (key == null) return;

                    if (!haveBackup)
                    {
                        originalPath = key.GetValue("WallPaper") as string;
                        originalStyle = key.GetValue("WallpaperStyle") as string;
                        originalTile = key.GetValue("TileWallpaper") as string;
                    }

                    key.SetValue("WallPaper", path, RegistryValueKind.String);
                    key.SetValue("WallpaperStyle", "10", RegistryValueKind.String);
                    key.SetValue("TileWallpaper", "0", RegistryValueKind.String);
                }

                SystemParametersInfo(
                    SPI_SETDESKWALLPAPER, 0, path,
                    SPIF_UPDATEINIFILE | SPIF_SENDCHANGE);

                applied = true;
                Directory.CreateDirectory(Trace.Dir);
                File.WriteAllLines(BackupFile, new string[]
                {
                    originalPath ?? "",
                    originalStyle ?? "",
                    originalTile ?? ""
                });
                Trace.Write("обои: поставил свинку");
            }
            catch (Exception ex)
            {
                applied = false;
                Trace.Write("обои не поставились: " + ex.Message);
            }
        }

        /// <summary>Повторно включает свинку, не перезаписывая сохранённые обои.</summary>
        public void Load(string path)
        {
            try
            {
                SystemParametersInfo(
                    SPI_SETDESKWALLPAPER, 0, path,
                    SPIF_UPDATEINIFILE | SPIF_SENDCHANGE);
                applied = true;
                Trace.Write("обои: свинка включена снова");
            }
            catch (Exception ex)
            {
                Trace.Write("обои не включились: " + ex.Message);
            }
        }

        public void Restore()
        {
            if (!applied) return;
            applied = false;
            try
            {
                using (RegistryKey key = Registry.CurrentUser.OpenSubKey(
                    @"Control Panel\Desktop", true))
                {
                    if (key != null)
                    {
                        if (originalPath != null)
                            key.SetValue("WallPaper", originalPath, RegistryValueKind.String);
                        if (originalStyle != null)
                            key.SetValue("WallpaperStyle", originalStyle, RegistryValueKind.String);
                        if (originalTile != null)
                            key.SetValue("TileWallpaper", originalTile, RegistryValueKind.String);
                    }
                }

                if (!string.IsNullOrEmpty(originalPath))
                {
                    SystemParametersInfo(
                        SPI_SETDESKWALLPAPER, 0, originalPath,
                        SPIF_UPDATEINIFILE | SPIF_SENDCHANGE);
                }
                try { File.Delete(BackupFile); } catch { }
                Trace.Write("обои: вернул как было");
            }
            catch (Exception ex)
            {
                Trace.Write("обои не вернулись: " + ex.Message);
            }
        }

        public static void RestoreSaved()
        {
            try
            {
                if (!File.Exists(BackupFile)) return;
                string[] lines = File.ReadAllLines(BackupFile);
                if (lines.Length < 3) return;

                using (RegistryKey key = Registry.CurrentUser.OpenSubKey(
                    @"Control Panel\Desktop", true))
                {
                    if (key != null)
                    {
                        key.SetValue("WallPaper", lines[0], RegistryValueKind.String);
                        key.SetValue("WallpaperStyle", lines[1], RegistryValueKind.String);
                        key.SetValue("TileWallpaper", lines[2], RegistryValueKind.String);
                    }
                }
                if (!string.IsNullOrEmpty(lines[0]))
                {
                    SystemParametersInfo(
                        SPI_SETDESKWALLPAPER, 0, lines[0],
                        SPIF_UPDATEINIFILE | SPIF_SENDCHANGE);
                }
                File.Delete(BackupFile);
            }
            catch { }
        }

        [DllImport("user32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        static extern bool SystemParametersInfo(
            int action, int param, string value, int winIni);
    }

    class VolumeGuard
    {
        IAudioEndpointVolume endpoint;
        float original = -1f;

        public void Max()
        {
            try
            {
                var enumerator = (IMMDeviceEnumerator)new MMDeviceEnumerator();
                IMMDevice device;
                enumerator.GetDefaultAudioEndpoint(0, 0, out device);
                if (device == null) return;

                object obj;
                Guid iid = typeof(IAudioEndpointVolume).GUID;
                device.Activate(ref iid, 23, IntPtr.Zero, out obj);
                endpoint = obj as IAudioEndpointVolume;
                if (endpoint == null) return;

                Guid context = Guid.Empty;
                float value;
                endpoint.GetMasterVolumeLevelScalar(out value);
                original = value;
                endpoint.SetMasterVolumeLevelScalar(1f, ref context);
                Trace.Write("громкость: " + (int)(original * 100) + "% -> 100%");
            }
            catch (Exception ex)
            {
                endpoint = null;
                Trace.Write("громкость не поднялась: " + ex.Message);
            }
        }

        public void Restore()
        {
            if (endpoint == null || original < 0f) return;
            try
            {
                Guid context = Guid.Empty;
                endpoint.SetMasterVolumeLevelScalar(original, ref context);
                Trace.Write("громкость: вернул " + (int)(original * 100) + "%");
            }
            catch (Exception ex)
            {
                Trace.Write("громкость не вернулась: " + ex.Message);
            }
            endpoint = null;
        }
    }

    [ComImport]
    [Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")]
    class MMDeviceEnumerator
    {
    }

    [ComImport]
    [Guid("A95664D2-9614-4F35-A746-DE8DB63617E6")]
    [InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IMMDeviceEnumerator
    {
        int EnumAudioEndpoints(int dataFlow, int stateMask, out IntPtr devices);
        int GetDefaultAudioEndpoint(int dataFlow, int role, out IMMDevice device);
        int GetDevice(string id, out IMMDevice device);
        int RegisterEndpointNotificationCallback(IntPtr client);
        int UnregisterEndpointNotificationCallback(IntPtr client);
    }

    [ComImport]
    [Guid("D666063F-1587-4E43-81F1-B948E807363F")]
    [InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IMMDevice
    {
        int Activate(
            ref Guid iid,
            int clsCtx,
            IntPtr activationParams,
            [MarshalAs(UnmanagedType.IUnknown)] out object instance);
        int OpenPropertyStore(int access, out IntPtr store);
        int GetId([MarshalAs(UnmanagedType.LPWStr)] out string id);
        int GetState(out int state);
    }

    [ComImport]
    [Guid("5CDF2C82-841E-4546-9722-0CF74078229A")]
    [InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IAudioEndpointVolume
    {
        int RegisterControlChangeNotify(IntPtr notify);
        int UnregisterControlChangeNotify(IntPtr notify);
        int GetChannelCount(out int count);
        int SetMasterVolumeLevel(float level, ref Guid context);
        int SetMasterVolumeLevelScalar(float level, ref Guid context);
        int GetMasterVolumeLevel(out float level);
        int GetMasterVolumeLevelScalar(out float level);
        int GetChannelVolumeLevel(int channel, out float level);
        int SetChannelVolumeLevel(int channel, float level, ref Guid context);
        int GetChannelVolumeLevelScalar(int channel, out float level);
        int SetChannelVolumeLevelScalar(int channel, float level, ref Guid context);
        int SetMute([MarshalAs(UnmanagedType.Bool)] bool mute, ref Guid context);
        int GetMute([MarshalAs(UnmanagedType.Bool)] out bool mute);
        int GetVolumeStepInfo(out int step, out int stepCount);
        int VolumeStepUp(ref Guid context);
        int VolumeStepDown(ref Guid context);
        int QueryHardwareSupport(out int mask);
        int GetVolumeRange(out float min, out float max, out float increment);
    }
}