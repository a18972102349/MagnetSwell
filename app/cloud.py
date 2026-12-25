"""Optional Real-Debrid adapter for a local, single-user client.

API reference: https://api.real-debrid.com/
The caller owns credentials and scheduling. Stop polling on ready/error.
"""
import json
import re
from http.client import HTTPException
from urllib.error import HTTPError
from urllib.parse import parse_qs, urlencode, urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener

_BASE = "https://api.real-debrid.com/rest/1.0/"
_MAX_RESPONSE = 8 * 1024 * 1024
_VIDEO = (".mp4", ".m4v", ".webm", ".mov", ".mkv", ".avi", ".mpg", ".mpeg",
          ".ts", ".mts", ".m2ts", ".ogv", ".flv", ".wmv", ".rmvb", ".3gp")
_WAIT = {
    "magnet_conversion": "云端正在获取种子信息",
    "queued": "云端排队中",
    "downloading": "云端正在下载",
    "compressing": "云端正在整理文件",
    "uploading": "云端正在上传文件",
}
_FAILED = {
    "magnet_error": "云端无法获取种子信息，请检查磁力链接或尝试本地下载",
    "error": "云端任务失败，请在 Real-Debrid 查看详情",
    "virus": "云端检测到恶意文件，已停止播放",
    "dead": "云端任务已失效，可能没有可用的做种者",
}
_ERRORS = {
    5: "请求过于频繁，请稍后再试",
    7: "云端任务不存在或已删除",
    8: "令牌无效或已过期，请重新设置",
    14: "账户已锁定",
    18: "已达到服务商用量限制",
    20: "需要高级账户",
    21: "云端活动任务过多，请等待已有任务结束",
    22: "当前网络地址不允许访问该服务",
    23: "账户流量已用完",
    24: "云端文件暂不可用",
    25: "云端服务暂不可用",
    28: "服务商不允许访问该文件",
    29: "种子超出云端大小限制",
    30: "种子无效，请检查链接",
    33: "云端已有该任务，请在 Real-Debrid 中查看",
    34: "请求过于频繁，请稍后再试",
    35: "服务商因版权限制拒绝了该文件",
    36: "已达到服务商用量限制",
}
_HTTP_ERRORS = {
    400: "请求被拒绝，请检查磁力链接或文件",
    401: _ERRORS[8],
    403: "无操作权限，请检查账户状态和高级会员资格",
    404: _ERRORS[7],
    429: _ERRORS[34],
    503: _ERRORS[25],
}


class _NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args):
        # The authenticated request and its body must stay at the API origin.
        return None


def _request(token: str, endpoint: str, fields: dict | None = None) -> dict:
    token = token.strip() if isinstance(token, str) else ""
    if not token:
        raise ValueError("请先在设置中填写 Real-Debrid API 令牌")
    if not re.fullmatch(r"[A-Za-z0-9._~+/\-]+=*", token) or len(token) > 4096:
        raise ValueError("Real-Debrid 令牌格式不正确，请只填写令牌本身")
    try:
        body = urlencode(fields).encode("ascii") if fields is not None else None
        req = Request(_BASE + endpoint, data=body, headers={"Accept": "application/json"})
        req.add_unredirected_header("Authorization", "Bearer " + token)
        with build_opener(_NoRedirect()).open(req, timeout=12) as response:
            if response.status in (202, 204) and endpoint.startswith("torrents/selectFiles/"):
                return {}
            raw = response.read(_MAX_RESPONSE + 1)
        data = json.loads(raw) if len(raw) <= _MAX_RESPONSE else None
    except HTTPError as exc:
        code = None
        try:
            with exc:
                detail = json.loads(exc.read(16384))
                if isinstance(detail, dict):
                    code = int(detail.get("error_code"))
        except (OSError, HTTPException, ValueError, TypeError, OverflowError, RecursionError):
            pass
        if code == 31 and endpoint.startswith("torrents/selectFiles/"):
            return {}
        reason = _ERRORS.get(code) or _HTTP_ERRORS.get(exc.code, f"请求失败（HTTP {exc.code}）")
        raise ValueError("Real-Debrid " + reason) from None
    except (OSError, HTTPException):
        raise ValueError("无法连接 Real-Debrid，请检查网络后重试") from None
    except (ValueError, RecursionError):
        data = None
    if not isinstance(data, dict) or "error" in data:
        raise ValueError("Real-Debrid 返回的数据异常，请稍后重试")
    return data


def _task_id(value: str) -> str:
    if not isinstance(value, str) or not re.fullmatch(r"[a-zA-Z0-9_-]{1,128}", value):
        raise ValueError("云端任务编号无效")
    return value


def submit(token: str, magnet: str) -> str:
    """Send a user-selected magnet once. Do not auto-retry after a timeout."""
    magnet = magnet.strip() if isinstance(magnet, str) else ""
    if len(magnet) > 65536 or not magnet.lower().startswith("magnet:?"):
        raise ValueError("请填写完整的磁力链接")
    topics = parse_qs(urlsplit(magnet).query).get("xt", [])
    if not any(re.fullmatch(r"urn:(btih:([0-9a-f]{40}|[a-z2-7]{32})|btmh:1220[0-9a-f]{64})",
                            topic, re.I) for topic in topics):
        raise ValueError("磁力链接缺少有效的种子哈希")
    return _task_id(_request(token, "torrents/addMagnet", {"magnet": magnet}).get("id"))


def _number(value) -> int:
    try:
        return max(0, int(value))
    except (TypeError, ValueError, OverflowError):
        return 0


def _web_link(value) -> bool:
    if not isinstance(value, str) or re.search(r"[\x00-\x20\\\x7f]", value):
        return False
    try:
        parsed = urlsplit(value)
        return (parsed.scheme in ("http", "https") and bool(parsed.hostname)
                and parsed.username is None and parsed.port != 0)
    except ValueError:
        return False


def poll(token: str, task_id: str) -> dict:
    """Advance at most one step. A ready URL is sensitive and can expire."""
    task_id = _task_id(task_id)
    info = _request(token, "torrents/info/" + task_id)
    status = str(info.get("status", ""))
    name = str(info.get("filename") or "")
    percent = min(100, _number(info.get("progress")))

    def result(state, message, url=""):
        return dict(state=state, progress=100 if state == "ready" else percent,
                    message=message, name=name, url=url)

    if status in _WAIT:
        return result("waiting", _WAIT[status])
    if status not in ("waiting_files_selection", "downloaded"):
        return result("error", _FAILED.get(status, "未知的云端任务状态，请在 Real-Debrid 查看"))

    files = info.get("files")
    if not isinstance(files, list) or not all(isinstance(f, dict) for f in files):
        raise ValueError("Real-Debrid 返回的文件列表异常")
    selected = [f for f in files if _number(f.get("selected")) == 1]
    candidates = selected if status == "downloaded" else files
    videos = [f for f in candidates if str(f.get("path")).lower().endswith(_VIDEO)]
    if not videos:
        return result("error", "没有找到可播放的视频，请检查云端任务或使用本地下载")
    main = max(videos, key=lambda f: _number(f.get("bytes")))
    name = main["path"].replace("\\", "/").rsplit("/", 1)[-1]
    if status == "waiting_files_selection":
        fid = str(main.get("id"))
        if not re.fullmatch(r"[0-9]+", fid):
            raise ValueError("云端视频文件编号无效")
        _request(token, "torrents/selectFiles/" + task_id, {"files": fid})
        return result("waiting", "已选择体积最大的视频，等待云端下载")

    links = info.get("links")
    if not isinstance(links, list) or len(links) != len(selected):
        return result("error", "无法匹配云端视频与文件链接，请在 Real-Debrid 检查分卷或压缩包")
    link = links[selected.index(main)]
    if not _web_link(link):
        raise ValueError("云端返回了无效的文件链接")
    media = _request(token, "unrestrict/link", {"link": link})
    url = media.get("download")
    if not _web_link(url):
        raise ValueError("Real-Debrid 未返回有效的播放地址")
    if media.get("filename") and not str(media["filename"]).lower().endswith(_VIDEO):
        return result("error", "云端返回的文件不是可直接播放的视频")
    return result("ready", "云端视频已就绪", url)
