using System;
using System.Drawing;
using System.Diagnostics;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

namespace MagnetSwell {
    // A separate profile for the third-party site. It has no local session,
    // no host objects and no message bridge to the client. A user click can
    // offer a magnet for preview. Starting the transfer needs confirmation.
    sealed class Yuhua : Form {
        public const string Home = "https://www.yuhuage.win/";
        readonly WebView2 site = new WebView2();
        readonly ToolStrip strip = new ToolStrip();
        readonly Label note = new Label();
        readonly string profile;
        readonly Action<string> send;
        Uri address;
        public static bool Allowed(Uri link) {
            return link != null && link.Scheme == "https" && link.IsDefaultPort &&
                link.UserInfo.Length == 0 && (link.Host == "www.yuhuage.win" || link.Host == "yuhuage.win");
        }
        public Yuhua(Uri location, string folder, Action<string> open) {
            profile = folder;
            address = location;
            send = open;
            Text = "雨花阁 · 网页搜索";
            Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath);
            MinimumSize = new Size(760,500);
            Size = new Size(Math.Min(1060,Screen.PrimaryScreen.WorkingArea.Width-60),
                            Math.Min(760,Screen.PrimaryScreen.WorkingArea.Height-60));
            StartPosition = FormStartPosition.CenterParent;
            strip.GripStyle = ToolStripGripStyle.Hidden;
            strip.RenderMode = ToolStripRenderMode.System;
            strip.Font = new Font("Microsoft YaHei UI",10F);
            strip.Padding = new Padding(12,7,12,7);
            strip.Items.Add("返回",null,delegate { if (site.CanGoBack) site.GoBack(); });
            strip.Items.Add("雨花阁首页",null,delegate { Navigate(new Uri(Home)); });
            strip.Items.Add("刷新",null,delegate { if (site.CoreWebView2 != null) site.Reload(); });
            strip.Items.Add(new ToolStripSeparator());
            strip.Items.Add("用浏览器打开",null,delegate {
                try { Process.Start(new ProcessStartInfo(address.AbsoluteUri) { UseShellExecute = true }); }
                catch { note.Text = "无法打开此网址。请检查默认浏览器设置。"; }
            });
            var paste = strip.Items.Add("从剪贴板导入磁链",null,delegate {
                try {
                    string s = Clipboard.GetText().Trim();
                    if (!IsMagnet(s)) { note.Text = "请先复制一条以 magnet:? 开头的磁力链接，再导入。"; return; }
                    Transfer(s);
                } catch { note.Text = "暂时无法读取剪贴板，请复制链接后再试。"; }
            });
            paste.ForeColor = Color.FromArgb(8,127,115);
            paste.Alignment = ToolStripItemAlignment.Right;
            note.Dock = DockStyle.Top;
            note.AutoSize = false;
            note.Height = 38;
            note.BackColor = Color.FromArgb(229,247,243);
            note.ForeColor = Color.FromArgb(20,89,88);
            note.Padding = new Padding(14,0,0,0);
            note.TextAlign = ContentAlignment.MiddleLeft;
            note.Font = new Font("Microsoft YaHei UI",9F);
            note.Text = "第三方网页 www.yuhuage.win  ·  可能需要站内验证。若未显示结果，可返回站点首页重新搜索。";
            site.Dock = DockStyle.Fill;
            Controls.Add(site);
            Controls.Add(note);
            Controls.Add(strip);
            Shown += Start;
        }
        public void Navigate(Uri link) {
            if (!Allowed(link)) return;
            address = link;
            if (site.CoreWebView2 != null) site.CoreWebView2.Navigate(link.AbsoluteUri);
        }
        static bool IsMagnet(string s) {
            return s != null && s.Length <= 64000 && s.StartsWith("magnet:?",StringComparison.OrdinalIgnoreCase)
                && s.IndexOfAny(new char[]{'\r','\n','\0'}) < 0;
        }
        void Transfer(string s) {
            if (!IsMagnet(s) || IsDisposed) return;
            BeginInvoke(new Action(delegate {
                if (!IsDisposed) { send(s); Close(); }
            }));
        }
        async void Start(object sender, EventArgs e) {
            try {
                var env = await CoreWebView2Environment.CreateAsync(null,profile);
                if (Disposing || IsDisposed) return;
                await site.EnsureCoreWebView2Async(env);
                if (Disposing || IsDisposed) return;
                var core = site.CoreWebView2;
                core.Settings.AreDevToolsEnabled = false;
                core.Settings.AreHostObjectsAllowed = false;
                core.Settings.IsWebMessageEnabled = false;
                core.Settings.IsGeneralAutofillEnabled = false;
                core.Settings.IsPasswordAutosaveEnabled = false;
                core.NavigationStarting += delegate(object s,CoreWebView2NavigationStartingEventArgs ev) {
                    Uri next;
                    if (Uri.TryCreate(ev.Uri,UriKind.Absolute,out next) && Allowed(next)) {
                        address = next;
                        return;
                    }
                    ev.Cancel = true;
                    if (ev.IsUserInitiated && IsMagnet(ev.Uri)) Transfer(ev.Uri);
                };
                core.LaunchingExternalUriScheme += delegate(object s,CoreWebView2LaunchingExternalUriSchemeEventArgs ev) {
                    ev.Cancel = true;
                    if (ev.IsUserInitiated && IsMagnet(ev.Uri)) Transfer(ev.Uri);
                };
                core.NewWindowRequested += delegate(object s,CoreWebView2NewWindowRequestedEventArgs ev) {
                    ev.Handled = true;
                    if (!ev.IsUserInitiated) return;
                    Uri next;
                    if (IsMagnet(ev.Uri)) Transfer(ev.Uri);
                    else if (Uri.TryCreate(ev.Uri,UriKind.Absolute,out next) && Allowed(next)) {
                        BeginInvoke(new Action(delegate { Navigate(next); }));
                    }
                };
                core.PermissionRequested += delegate(object s,CoreWebView2PermissionRequestedEventArgs ev) {
                    ev.State = CoreWebView2PermissionState.Deny;
                };
                core.DownloadStarting += delegate(object s,CoreWebView2DownloadStartingEventArgs ev) { ev.Cancel = true; };
                core.NavigationCompleted += delegate(object s,CoreWebView2NavigationCompletedEventArgs ev) {
                    if (!ev.IsSuccess && ev.WebErrorStatus != CoreWebView2WebErrorStatus.OperationCanceled)
                        note.Text = "当前网络无法打开雨花阁。可尝试站点首页，或关闭窗口后使用其他磁力网站。";
                };
                Navigate(address);
            } catch {
                if (!IsDisposed) note.Text = "网页组件未就绪，可以点击「用浏览器打开」访问雨花阁。";
            }
        }
    }
}
