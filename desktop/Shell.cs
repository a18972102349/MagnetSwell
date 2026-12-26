using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Threading;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;
using Timer = System.Windows.Forms.Timer;

[assembly: System.Reflection.AssemblyTitle("磁涌")]
[assembly: System.Reflection.AssemblyCompany("MagnetSwell")]
[assembly: System.Reflection.AssemblyProduct("磁涌 Windows 客户端")]
[assembly: System.Reflection.AssemblyVersion("2.1.1.0")]
[assembly: System.Reflection.AssemblyFileVersion("2.1.1.0")]

namespace MagnetSwell {
    sealed class Shell : Form {
        const string Title = "磁涌";
        readonly WebView2 view = new WebView2();
        readonly Label status = new Label();
        readonly Timer watch = new Timer();
        readonly EventWaitHandle stop, show;
        readonly Process owner;
        readonly Uri home;
        readonly string profile;
        FormWindowState restored = FormWindowState.Normal;
        FormWindowState beforeVideo;
        bool fullscreen;
        Yuhua rain;

        public Shell(Uri url, string data, Process parent, bool isolated) {
            owner = parent;
            profile = data;
            home = url;
            stop = new EventWaitHandle(false, EventResetMode.AutoReset, @"Local\MagnetSwell.Stop." + owner.Id);
            if (!isolated)
                show = new EventWaitHandle(false, EventResetMode.AutoReset, @"Local\MagnetSwell.Show.2");
            Text = isolated ? Title + " 2.1.1 · 隔离预览" : Title + " 2.1.1";
            Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath);
            StartPosition = FormStartPosition.CenterScreen;
            AutoScaleMode = AutoScaleMode.Dpi;
            AutoScaleDimensions = new SizeF(96F,96F);
            Rectangle area = Screen.PrimaryScreen.WorkingArea;
            MinimumSize = new Size(850,580);
            Size = new Size(Math.Min(1280,area.Width-48),Math.Min(860,area.Height-42));
            BackColor = Color.FromArgb(245,248,250);
            status.Text = "磁涌    正在打开资源库…";
            status.TextAlign = ContentAlignment.MiddleCenter;
            status.Font = new Font("Microsoft YaHei UI",14F);
            status.ForeColor = Color.FromArgb(8,127,115);
            status.Dock = DockStyle.Fill;
            view.Dock = DockStyle.Fill;
            view.DefaultBackgroundColor = BackColor;
            Controls.Add(view);
            Controls.Add(status);
            status.BringToFront();
            Resize += delegate {
                if (WindowState != FormWindowState.Minimized) restored = WindowState;
            };
            watch.Interval = 220;
            watch.Tick += delegate {
                if (owner.HasExited || stop.WaitOne(0)) { Close(); return; }
                if (show != null && show.WaitOne(0)) {
                    if (WindowState == FormWindowState.Minimized) WindowState = restored;
                    Show();
                    BringToFront();
                    Activate();
                }
            };
            watch.Start();
            Shown += Initialize;
            FormClosed += delegate {
                watch.Stop();
                watch.Dispose();
                view.Dispose();
                stop.Dispose();
                if (show != null) show.Dispose();
            };
        }

        void FullScreenChanged(object sender,object args) {
            bool enter = view.CoreWebView2.ContainsFullScreenElement;
            if (enter == fullscreen) return;
            fullscreen = enter;
            if (enter) {
                beforeVideo = WindowState;
                WindowState = FormWindowState.Normal;
                FormBorderStyle = FormBorderStyle.None;
                WindowState = FormWindowState.Maximized;
            } else {
                WindowState = FormWindowState.Normal;
                FormBorderStyle = FormBorderStyle.Sizable;
                WindowState = beforeVideo;
            }
        }

        void External(object sender,CoreWebView2NewWindowRequestedEventArgs e) {
            e.Handled = true;
            Uri link;
            if (!Uri.TryCreate(e.Uri,UriKind.Absolute,out link)) return;
            if (Yuhua.Allowed(link)) {
                BeginInvoke(new Action(delegate {
                    if (rain == null || rain.IsDisposed) {
                        rain = new Yuhua(link,Path.Combine(profile,"Sites"),delegate(string magnet) {
                            Activate();
                            view.CoreWebView2.PostWebMessageAsString(magnet);
                        });
                        rain.Show(this);
                    } else {
                        rain.Navigate(link);
                        if (rain.WindowState == FormWindowState.Minimized) rain.WindowState = FormWindowState.Normal;
                        rain.Activate();
                    }
                }));
                return;
            }
            if (!e.IsUserInitiated) return;
            if (link == new Uri(home,"/licenses")) {
                BeginInvoke(new Action(delegate {
                using (Form dialog = new Form()) {
                    dialog.Text = "第三方许可";
                    dialog.Icon = Icon;
                    dialog.StartPosition = FormStartPosition.CenterParent;
                    dialog.ClientSize = new Size(780,560);
                    var text = new TextBox();
                    text.Multiline = true;
                    text.ReadOnly = true;
                    text.WordWrap = true;
                    text.ScrollBars = ScrollBars.Vertical;
                    text.Dock = DockStyle.Fill;
                    text.Font = new Font("Microsoft YaHei UI",10F);
                    text.Text = File.ReadAllText(Path.Combine(AppDomain.CurrentDomain.BaseDirectory,"..","THIRD_PARTY.txt")).Replace("\r\n","\n").Replace("\n","\r\n");
                    dialog.Controls.Add(text);
                    text.Select(0,0);
                    dialog.ShowDialog(this);
                }
                }));
                return;
            }
            if (link.Scheme != Uri.UriSchemeHttps && link.Scheme != Uri.UriSchemeHttp) return;
            if (link.UserInfo.Length>0 || link.IsLoopback) return;
            try { Process.Start(new ProcessStartInfo(link.AbsoluteUri) { UseShellExecute = true }); }
            catch { MessageBox.Show(this,"无法打开此链接，请检查系统的默认浏览器。",Title); }
        }

        async void Initialize(object sender, EventArgs e) {
            try {
                CoreWebView2Environment.SetLoaderDllFolderPath(AppDomain.CurrentDomain.BaseDirectory);
                var env = await CoreWebView2Environment.CreateAsync(null,Path.Combine(profile,"Client"));
                if (IsDisposed || Disposing) return;
                await view.EnsureCoreWebView2Async(env);
                if (IsDisposed || Disposing) return;
                var core = view.CoreWebView2;
                core.Settings.AreDevToolsEnabled = false;
                core.Settings.AreHostObjectsAllowed = false;
                core.Settings.IsWebMessageEnabled = true;
                core.Settings.IsStatusBarEnabled = false;
                core.Settings.IsGeneralAutofillEnabled = false;
                core.Settings.IsPasswordAutosaveEnabled = false;
                core.NewWindowRequested += External;
                core.ContainsFullScreenElementChanged += FullScreenChanged;
                core.NavigationStarting += delegate(object s,CoreWebView2NavigationStartingEventArgs ev) {
                    Uri next;
                    ev.Cancel = !Uri.TryCreate(ev.Uri,UriKind.Absolute,out next) || next != home;
                };
                core.DownloadStarting += delegate(object s,CoreWebView2DownloadStartingEventArgs ev) { ev.Cancel = true; };
                core.NavigationCompleted += delegate(object s,CoreWebView2NavigationCompletedEventArgs ev) {
                    if (IsDisposed || Disposing) return;
                    if (ev.IsSuccess) {
                        status.Hide();
                        view.Focus();
                    } else if (status.Visible) {
                        status.Text = "未能连接到本地程序，请关闭后重新启动。";
                    }
                };
                core.ProcessFailed += delegate(object s,CoreWebView2ProcessFailedEventArgs ev) {
                    if (ev.ProcessFailedKind == CoreWebView2ProcessFailedKind.RenderProcessExited)
                        core.Reload();
                    else if (ev.ProcessFailedKind == CoreWebView2ProcessFailedKind.BrowserProcessExited) {
                        status.Text = "窗口组件已停止。请退出磁涌并重新启动。";
                        status.Show();
                    }
                };
                core.Navigate(home.AbsoluteUri);
            } catch (Exception ex) {
                if (!IsDisposed && !Disposing) {
                    string msg = "无法打开桌面窗口。请安装或修复 Microsoft Edge WebView2 运行时后重试。\n\n"+ex.Message;
                    MessageBox.Show(this,msg,Title,MessageBoxButtons.OK,MessageBoxIcon.Warning);
                    Close();
                }
            }
        }

        [STAThread]
        static int Main(string[] args) {
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            try {
                Uri addr = new Uri(args[0]);
                if (addr.Host != "127.0.0.1" || addr.Scheme != "http" || addr.AbsolutePath != "/") return 2;
                using (var process = Process.GetProcessById(Int32.Parse(args[2])))
                using (var app = new Shell(addr,args[1],process,args.Length>3)) {
                    Application.Run(app);
                }
                return 0;
            } catch (Exception ex) {
                MessageBox.Show("无法初始化窗口。\n"+ex.Message,Title,MessageBoxButtons.OK,MessageBoxIcon.Error);
                return 1;
            }
        }
    }
}
