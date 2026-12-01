using System;
using System.Drawing;
using System.IO;
using System.Net;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;
using System.Windows.Forms;

namespace HryuPult
{
    /// <summary>
    /// Хрю-пульт: отправляет команды телефону через сообщество VK.
    ///
    /// Токен и id сообщества лежат в config.ini рядом с программой (или в
    /// %APPDATA%\HryuPult\config.ini). Пульт сам узнаёт, кто хозяин, из первого
    /// сообщения в сообществе, и показывает ответы телефона в журнале.
    /// </summary>
    static class Program
    {
        [STAThread]
        static void Main()
        {
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            Application.Run(new PultForm());
        }
    }

    class PultForm : Form
    {
        const string Api = "https://api.vk.com/method/";
        const string Version = "5.199";

        readonly JavaScriptSerializer json = new JavaScriptSerializer();
        readonly object gate = new object();
        readonly object sendGate = new object();

        DateTime lastSendAt = DateTime.MinValue;
        DateTime blockedUntil = DateTime.MinValue;

        string token = "";
        string group = "";
        long owner = 0;

        Thread worker;
        volatile bool running = true;

        Label statusLabel;
        TextBox log;
        readonly System.Collections.Generic.List<Button> buttons =
            new System.Collections.Generic.List<Button>();

        public PultForm()
        {
            // Без TLS 1.2 VK API не отвечает из .NET 4.0.
            ServicePointManager.SecurityProtocol = (SecurityProtocolType)3072;
            ServicePointManager.Expect100Continue = false;

            Text = "Хрю-пульт";
            ClientSize = new Size(600, 560);
            MinimumSize = new Size(560, 520);
            StartPosition = FormStartPosition.CenterScreen;
            BackColor = Color.FromArgb(16, 18, 24);
            ForeColor = Color.FromArgb(242, 243, 247);
            Font = new Font("Segoe UI", 10f);

            Controls.Add(new Label
            {
                Text = "🐷  Хрю-пульт",
                Font = new Font("Segoe UI", 18f, FontStyle.Bold),
                ForeColor = Color.FromArgb(240, 103, 154),
                AutoSize = true,
                Location = new Point(20, 14)
            });

            Controls.Add(new Label
            {
                Text = "Команды идут через сообщество VK — телефон может быть где угодно, лишь бы в интернете.",
                ForeColor = Color.FromArgb(154, 161, 174),
                AutoSize = true,
                Location = new Point(22, 54)
            });

            statusLabel = new Label
            {
                Text = "Подключаюсь…",
                ForeColor = Color.FromArgb(154, 161, 174),
                AutoSize = false,
                Size = new Size(ClientSize.Width - 44, 40),
                Location = new Point(22, 78)
            };
            Controls.Add(statusLabel);

            AddButton("Хрюкнуть", 22, 126, 170, delegate { Send("/oink"); });
            AddButton("Пранк", 205, 126, 170, delegate { Send("/prank"); });
            AddButton("Статус", 388, 126, 170, delegate { Send("/status"); });

            AddButton("Громче", 22, 168, 170, delegate { Send("/loud"); });
            AddButton("Тише", 205, 168, 170, delegate { Send("/quiet"); });
            AddButton("Выключить пульт", 388, 168, 170, delegate { Send("/stop"); });

            AddButton("Открыть сообщество", 22, 210, 170, delegate { OpenCommunity(); });
            AddButton("Проверить связь", 205, 210, 170, delegate { ThreadPool.QueueUserWorkItem(delegate { CheckToken(); }); });
            AddButton("Помощь", 388, 210, 170, delegate { Help(); });

            log = new TextBox
            {
                Location = new Point(22, 258),
                Size = new Size(ClientSize.Width - 44, ClientSize.Height - 288),
                Multiline = true,
                ReadOnly = true,
                ScrollBars = ScrollBars.Vertical,
                BackColor = Color.FromArgb(11, 13, 17),
                ForeColor = Color.FromArgb(120, 200, 130),
                BorderStyle = BorderStyle.FixedSingle,
                Font = new Font("Consolas", 9f),
                Anchor = AnchorStyles.Top | AnchorStyles.Left | AnchorStyles.Right | AnchorStyles.Bottom
            };
            Controls.Add(log);

            Load += delegate { Start(); };
            FormClosing += delegate { Shutdown(); };
        }

        Button AddButton(string text, int x, int y, int w, Action onClick)
        {
            var button = new Button
            {
                Text = text,
                Location = new Point(x, y),
                Size = new Size(w, 34),
                FlatStyle = FlatStyle.Flat,
                BackColor = Color.FromArgb(27, 30, 38),
                ForeColor = Color.FromArgb(242, 243, 247)
            };
            button.FlatAppearance.BorderColor = Color.FromArgb(60, 66, 80);
            button.Click += delegate { onClick(); };
            Controls.Add(button);
            buttons.Add(button);
            return button;
        }

        // ------------------------------------------------------------- запуск

        void Start()
        {
            if (!LoadConfig())
            {
                Log("Нет токена сообщества.");
                Log("Положи рядом с пультом config.ini:");
                Log("  token=vk1.a...");
                Log("  group=243876028");
                SetStatus("Не настроен");
                foreach (Button button in buttons) button.Enabled = false;
                return;
            }

            SetStatus("Сообщество: club" + group + "  ·  соединяюсь…");
            Log("Пульт запущен, сообщество vk.com/club" + group);

            worker = new Thread(Loop);
            worker.IsBackground = true;
            worker.Start();
        }

        bool LoadConfig()
        {
            foreach (string path in ConfigPaths())
            {
                try
                {
                    if (!File.Exists(path)) continue;

                    foreach (string raw in File.ReadAllLines(path))
                    {
                        string line = raw.Trim();
                        if (line.Length == 0 || line.StartsWith("#")) continue;

                        int eq = line.IndexOf('=');
                        if (eq <= 0) continue;

                        string key = line.Substring(0, eq).Trim().ToLowerInvariant();
                        string value = line.Substring(eq + 1).Trim();

                        if (key == "token") token = value;
                        else if (key == "group") group = value;
                        else if (key == "owner" && value.Length > 0)
                        {
                            long parsed;
                            if (long.TryParse(value, out parsed)) owner = parsed;
                        }
                    }

                    if (token.Length > 0 && group.Length > 0) return true;
                }
                catch { }
            }
            return false;
        }

        static string[] ConfigPaths()
        {
            string local = Path.Combine(
                Path.GetDirectoryName(Application.ExecutablePath), "config.ini");
            string roaming = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData),
                "HryuPult", "config.ini");
            return new string[] { local, roaming };
        }

        void SaveOwner()
        {
            try
            {
                string path = ConfigPaths()[0];
                string[] lines = new string[]
                {
                    "# Хрю-пульт: не показывай этот файл никому",
                    "token=" + token,
                    "group=" + group,
                    "owner=" + owner
                };
                File.WriteAllLines(path, lines, new UTF8Encoding(false));
            }
            catch { }
        }

        // ------------------------------------------------------------- VK API

        string Call(string method, string body)
        {
            string url = Api + method;
            string data = "access_token=" + Uri.EscapeDataString(token) +
                          "&v=" + Version + body;

            HttpWebRequest request = (HttpWebRequest)WebRequest.Create(url);
            request.Method = "POST";
            request.ContentType = "application/x-www-form-urlencoded; charset=UTF-8";
            request.Timeout = 15000;
            request.ReadWriteTimeout = 15000;
            request.Proxy = null;
            request.ServicePoint.Expect100Continue = false;

            byte[] bytes = Encoding.UTF8.GetBytes(data);
            request.ContentLength = bytes.Length;

            using (Stream stream = request.GetRequestStream())
            {
                stream.Write(bytes, 0, bytes.Length);
            }

            using (HttpWebResponse response = (HttpWebResponse)request.GetResponse())
            using (StreamReader reader = new StreamReader(response.GetResponseStream(), Encoding.UTF8))
            {
                return reader.ReadToEnd();
            }
        }

        string LongPoll(string url)
        {
            HttpWebRequest request = (HttpWebRequest)WebRequest.Create(url);
            request.Method = "GET";
            request.Timeout = 45000;
            request.ReadWriteTimeout = 45000;
            request.Proxy = null;
            request.KeepAlive = false;

            using (HttpWebResponse response = (HttpWebResponse)request.GetResponse())
            using (StreamReader reader = new StreamReader(response.GetResponseStream(), Encoding.UTF8))
            {
                return reader.ReadToEnd();
            }
        }

        void Loop()
        {
            string server = null;
            string key = null;
            string ts = null;
            int errors = 0;
            bool announced = false;

            while (running)
            {
                if (server == null || key == null)
                {
                    try
                    {
                        var root = json.DeserializeObject(Call(
                            "groups.getLongPollServer", "&group_id=" + group))
                            as System.Collections.Generic.Dictionary<string, object>;

                        object responseValue = null;
                        var parsed =
                            (root != null && root.TryGetValue("response", out responseValue))
                                ? responseValue as System.Collections.Generic.Dictionary<string, object>
                                : null;

                        if (parsed == null ||
                            !parsed.ContainsKey("server") || !parsed.ContainsKey("key") || !parsed.ContainsKey("ts"))
                        {
                            string detail = "";
                            object errorValue;
                            if (root != null && root.TryGetValue("error", out errorValue))
                                detail = ": " + Shorten(json.Serialize(errorValue));
                            throw new InvalidOperationException("нет ключа LongPoll" + detail);
                        }

                        server = Convert.ToString(parsed["server"]);
                        key = Convert.ToString(parsed["key"]);
                        ts = Convert.ToString(parsed["ts"]);
                        errors = 0;
                        if (!announced)
                        {
                            announced = true;
                            Log("VK на связи, слушаю сообщения");
                        }
                        SetStatus(StatusText());
                    }
                    catch (Exception ex)
                    {
                        errors++;
                        if (errors == 1) Log("Связь с VK не поднялась: " + ex.Message);
                        SetStatus("Нет связи с api.vk.com");
                        Thread.Sleep(Math.Min(20000, 2000 * errors));
                        continue;
                    }
                }

                try
                {
                    string url = string.Format(
                        "{0}?act=a_check&v={1}&key={2}&ts={3}&wait=25",
                        server,
                        Version,
                        Uri.EscapeDataString(key),
                        Uri.EscapeDataString(ts == null ? "0" : ts));

                    string text = LongPoll(url);
                    var data = json.DeserializeObject(text)
                        as System.Collections.Generic.Dictionary<string, object>;

                    if (data == null) throw new InvalidOperationException("пустой ответ");

                    if (data.ContainsKey("failed"))
                    {
                        server = null;
                        key = null;
                        continue;
                    }

                    if (data.ContainsKey("ts")) ts = Convert.ToString(data["ts"]);

                    object updates;
                    if (data.TryGetValue("updates", out updates))
                    {
                        var list = updates as System.Collections.Generic.IEnumerable<object>;
                        if (list != null)
                        {
                            foreach (object item in list)
                            {
                                var update = item as System.Collections.Generic.Dictionary<string, object>;
                                if (update != null) HandleUpdate(update);
                            }
                        }
                    }
                }
                catch (Exception ex)
                {
                    errors++;
                    if (errors <= 2) Log("Обрыв связи: " + ex.Message);
                    SetStatus("Нет связи, переподключаюсь…");
                    Thread.Sleep(2000);
                    server = null;
                    key = null;
                }
            }
        }

        void HandleUpdate(System.Collections.Generic.Dictionary<string, object> update)
        {
            object typeValue;
            if (!update.TryGetValue("type", out typeValue)) return;
            string type = Convert.ToString(typeValue);
            if (type != "message_new" && type != "message_reply") return;

            object objectValue;
            if (!update.TryGetValue("object", out objectValue)) return;

            var obj = objectValue as System.Collections.Generic.Dictionary<string, object>;
            if (obj == null) return;

            System.Collections.Generic.Dictionary<string, object> message;
            if (type == "message_new")
            {
                object messageValue;
                if (!obj.TryGetValue("message", out messageValue)) return;
                message = messageValue as System.Collections.Generic.Dictionary<string, object>;
            }
            else
            {
                // message_reply: сообщение лежит прямо в object.
                message = obj;
            }
            if (message == null) return;

            string text = message.ContainsKey("text") ? Convert.ToString(message["text"]).Trim() : "";
            bool outgoing = message.ContainsKey("out") && Convert.ToInt32(message["out"]) == 1;
            long fromId = message.ContainsKey("from_id") ? Convert.ToInt64(message["from_id"]) : 0;

            if (text.Length == 0) return;

            if (!outgoing)
            {
                if (owner == 0)
                {
                    // Хозяином становится только тот, кто прислал команду.
                    if (!text.StartsWith("/")) return;
                    owner = fromId;
                    SaveOwner();
                    Log("Хозяин пульта определён: id" + owner);
                    SetStatus(StatusText());
                }
                if (fromId != owner) return;

                Log("ты: " + text);
            }
            else
            {
                // Ответы телефона приходят от сообщества.
                if (text.StartsWith("/")) return;
                Log("телефон: " + text);
            }
        }

        string StatusText()
        {
            return "Сообщество: club" + group +
                   "  ·  " + (owner > 0 ? "хозяин id" + owner : "напиши боту /start");
        }

        // ------------------------------------------------------------ действия

        void Send(string command)
        {
            if (owner == 0)
            {
                Log("Сначала напиши сообществу в VK команду /start — пульт узнает, кому отвечать.");
                return;
            }

            // VK ограничивает сообщества примерно 20 сообщениями в минуту на
            // пользователя. Без паузы кнопка в несколько кликов упирается в
            // flood control, и команды вообще перестают доходить.
            lock (sendGate)
            {
                DateTime now = DateTime.Now;
                if (now < blockedUntil)
                {
                    int wait = Math.Max(1, (int)Math.Ceiling((blockedUntil - now).TotalSeconds));
                    Log("VK временно ограничил сообщения. Подожди " + wait + " с.");
                    return;
                }
                if ((now - lastSendAt).TotalMilliseconds < 3000)
                {
                    Log("Не так часто: одна команда в 3 секунды.");
                    return;
                }
                lastSendAt = now;
            }

            string body = "&peer_id=" + owner +
                          "&message=" + Uri.EscapeDataString(command) +
                          "&random_id=" + DateTime.Now.Ticks % int.MaxValue;

            ThreadPool.QueueUserWorkItem(delegate
            {
                try
                {
                    string response = Call("messages.send", body);
                    if (response.IndexOf("\"error_code\":9", StringComparison.Ordinal) >= 0)
                    {
                        lock (sendGate) { blockedUntil = DateTime.Now.AddSeconds(60); }
                        Log("VK ограничил отправку (flood control): подожди минуту.");
                        return;
                    }
                    if (response.IndexOf("\"error\"", StringComparison.Ordinal) >= 0)
                    {
                        Log("не отправилось: " + Shorten(response));
                        return;
                    }
                    Log("→ " + command);
                }
                catch (Exception ex)
                {
                    Log("не отправилось: " + ex.Message);
                }
            });
        }

        void CheckToken()
        {
            try
            {
                string response = Call("groups.getById", "");
                if (response.IndexOf("\"error\"", StringComparison.Ordinal) >= 0)
                {
                    Log("Токен не принят: " + Shorten(response));
                    return;
                }

                var data = json.DeserializeObject(response)
                    as System.Collections.Generic.Dictionary<string, object>;
                object groupsValue;
                if (data != null && data.TryGetValue("response", out groupsValue))
                {
                    var wrapper = groupsValue as System.Collections.Generic.Dictionary<string, object>;
                    object listValue;
                    if (wrapper != null && wrapper.TryGetValue("groups", out listValue))
                    {
                        var list = listValue as System.Collections.Generic.IEnumerable<object>;
                        if (list != null)
                        {
                            foreach (object item in list)
                            {
                                var groupInfo = item as System.Collections.Generic.Dictionary<string, object>;
                                if (groupInfo == null) continue;
                                Log("Связь есть. Сообщество: " + Convert.ToString(groupInfo["name"]) +
                                    " (id " + Convert.ToString(groupInfo["id"]) + ")");
                                return;
                            }
                        }
                    }
                }
                Log("Связь есть.");
            }
            catch (Exception ex)
            {
                Log("Проверка не удалась: " + ex.Message);
            }
        }

        void OpenCommunity()
        {
            try { System.Diagnostics.Process.Start("https://vk.com/club" + group); }
            catch (Exception ex) { Log("Не открылось: " + ex.Message); }
        }

        void Help()
        {
            Log("Как пользоваться:");
            Log("1. Телефон в интернете, приложение «Хрю-вирус» запущено.");
            Log("2. Напиши сообществу в VK: /start");
            Log("3. Жми кнопки здесь — телефон хрюкает и запускает пранк.");
        }

        static string Shorten(string text)
        {
            if (text == null) return "";
            return text.Length > 200 ? text.Substring(0, 200) + "…" : text;
        }

        void SetStatus(string text)
        {
            if (InvokeRequired)
            {
                try { BeginInvoke(new Action<string>(SetStatus), text); }
                catch { }
                return;
            }
            statusLabel.Text = text;
        }

        void Log(string message)
        {
            // Копия журнала в файл: по ней видно, что было, даже если окно закрыто.
            try
            {
                string file = Path.Combine(
                    Path.GetDirectoryName(Application.ExecutablePath), "pult.log");
                var info = new FileInfo(file);
                if (info.Exists && info.Length > 200 * 1024) File.Delete(file);
                File.AppendAllText(
                    file,
                    DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss") + "  " + message + Environment.NewLine,
                    new UTF8Encoding(false));
            }
            catch { }

            if (InvokeRequired)
            {
                try { BeginInvoke(new Action<string>(LogToBox), message); }
                catch { }
                return;
            }

            LogToBox(message);
        }

        void LogToBox(string message)
        {
            lock (gate)
            {
                log.AppendText(DateTime.Now.ToString("HH:mm:ss") + "  " + message + Environment.NewLine);
            }
        }

        void Shutdown()
        {
            running = false;
            if (worker != null) worker.Join(200);
        }
    }
}