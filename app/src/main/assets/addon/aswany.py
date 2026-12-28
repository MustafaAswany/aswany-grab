"""
Aswany Downloader's add-on for the engine (yt-dlp).

yt-dlp looks for videos: a post that is only pictures ends with "no video found", and a post that mixes both
loses its pictures. The classes here add the pictures, at full size, for the sites people share the most.

Every photo is returned as an item with no formats, media_type "photo", and its address in "thumbnails".
When the reason of a failure is certain, the error starts with "aswany:<reason>", which Engine.kt turns into a message.
If a newer engine changes something this file needs, yt-dlp reports it and carries on without the add-on.
"""
import json
import re
import time
import urllib.parse

from yt_dlp.extractor.common import InfoExtractor
from yt_dlp.extractor.facebook import FacebookIE
from yt_dlp.extractor.pinterest import PinterestIE
from yt_dlp.extractor.reddit import RedditIE
from yt_dlp.extractor.tiktok import TikTokIE
from yt_dlp.extractor.twitter import TwitterIE
from yt_dlp.utils import ExtractorError, int_or_none, parse_qs, traverse_obj, unescapeHTML, url_or_none

MAX_PHOTOS = 60
PATIENCE = 45  # seconds for collecting the rest of a long album


# ------------------------------------------------------------------ shared

def walk(data, skip=()):
    """Every object inside data, in the order it appears. Keys that contain a word from skip are left out."""
    stack = [data]
    while stack:
        cur = stack.pop()
        if isinstance(cur, dict):
            yield cur
            stack.extend(
                v for k, v in reversed(cur.items())
                if isinstance(v, (dict, list)) and not any(s in k for s in skip))
        elif isinstance(cur, list):
            stack.extend(v for v in reversed(cur) if isinstance(v, (dict, list)))


def settled(reason, why):
    """An error that another try or a newer engine won't change: login, empty, unknown or gone."""
    return ExtractorError(f'aswany:{reason} {why}', expected=True)


def photo_item(pid, url, width=None, height=None, others=(), **info):
    """others: addresses of the same photo for when the first doesn't work, from best to worst."""
    copies = [{'url': url, 'width': int_or_none(width), 'height': int_or_none(height)}, *({'url': o} for o in others)]
    return {
        **info,
        'id': str(pid),
        'media_type': 'photo',
        'formats': [],
        'thumbnails': [{**c, 'preference': -n} for n, c in enumerate(copies)][::-1],
    }


def one_line(text, limit=90):
    text = ' '.join((text or '').split())
    return text if len(text) <= limit else text[:limit].rsplit(' ', 1)[0] + '…'


def as_post(ie, pid, items, title, uploader=None, description=None):
    """A post with one picture or many looks the same to the app: a list of items."""
    title = one_line(title) or (f'{uploader}' if uploader else f'Post {pid}')
    for item in items:
        item.setdefault('title', title)
    first = next((t['url'] for i in items for t in (i.get('thumbnails') or [])[-1:]), None)
    return {
        **ie.playlist_result(items, str(pid), title, description),
        'uploader': uploader,
        'thumbnail': first,
    }


def videos_of(info):
    """The items of a finished video extraction, whether it found one or several."""
    if info.get('_type') == 'playlist':
        return list(info.get('entries') or [])
    return [info]


# ------------------------------------------------------------------ Facebook

FB = 'https://www.facebook.com'
# Parts of a page that hold other people's pictures
OTHERS = ('comment', 'feedback', 'actors', 'owner', 'profile', 'ufi')
LOGIN = r'/(?:login|checkpoint)\b'


# Pages that came along with a share link: Facebook takes seconds to build one, so it isn't asked for twice
KEPT = {}


def fb_open(ie, url, pid, note):
    """A page and its data. Raises when Facebook asks for a login instead of showing the page."""
    page = KEPT.pop(url, None)
    if page is None:
        page, urlh = ie._download_webpage_handle(url, pid, note)
        if re.match(LOGIN, urllib.parse.urlparse(urlh.url).path):
            raise settled('login', 'Facebook shows this only to logged-in users')
    return page, fb_data(page)


def fb_data(page):
    """Facebook ships a page's content as JSON inside <script> tags."""
    found = []
    for raw in re.findall(r'<script type="application/json"[^>]*>({.*?})</script>', page):
        try:
            found.append(json.loads(raw))
        except ValueError:
            continue
    return found


def kind_of(node):
    """Photo, Video, the picture of an ad card (its own kinds), or None."""
    names = (node.get('__typename') or '', node.get('__isMedia') or '')
    if 'Video' in names:
        return 'Video'
    if 'Photo' in names:
        return 'Photo'
    return 'Card' if names[0].endswith('AttachmentMedia') else None


def pixels(url):
    """The size Facebook scaled a picture to, when only its address says so: ...stp=dst-jpg_p526x296_..."""
    hint = re.search(r'[?&]stp=[^&]*?_[ps](\d+)x(\d+)', url)
    return (int(hint[1]), int(hint[2])) if hint else (0, 0)


def fb_image(node):
    """The largest copy listed for one picture."""
    best = None
    for obj in walk(node, (*OTHERS, 'story', 'placeholder', 'blur', 'icon', 'logo')):
        url = url_or_none(obj.get('uri'))
        if not url:
            continue
        w, h = int_or_none(obj.get('width')) or 0, int_or_none(obj.get('height')) or 0
        # A copy without any size is the original
        area = w * h or pixels(url)[0] * pixels(url)[1] or 1 << 40
        if best is None or area > best['area']:
            best = {'url': url, 'width': w or None, 'height': h or None, 'area': area}
    return best


def fb_parts(attachments):
    """What a post is made of, in order: the pictures of an album, the cards of an ad, or a single attachment."""
    for att in attachments:
        for holder in walk(att, OTHERS):
            parts = traverse_obj(holder, ('all_subattachments', 'nodes', {list})) or holder.get('subattachments')
            if isinstance(parts, list) and parts:
                yield from parts
                break
        else:
            yield att


def fb_media(attachments):
    """(photos {id: picture}, videos {id: node}) of a post. The larger copy wins when one is listed twice."""
    photos, videos = {}, {}
    for number, part in enumerate(fb_parts(attachments), 1):
        nodes = [(kind_of(n), n) for n in walk(part, OTHERS) if kind_of(n)]
        clips = [n for kind, n in nodes if kind == 'Video' and n.get('id')]
        if clips:
            for n in clips:
                videos.setdefault(str(n['id']), n)
            continue
        real = [n for kind, n in nodes if kind == 'Photo' and n.get('id')]
        for pid, n in [(str(n['id']), n) for n in real] or [(f'card-{number}', n) for kind, n in nodes if kind != 'Video']:
            image = fb_image(n)
            if image and (pid not in photos or image['area'] > photos[pid]['area']):
                photos[pid] = image
    return photos, videos


def fb_first(data, *path):
    return next((v for block in data for obj in walk(block, ('comment', 'feedback')) if (v := traverse_obj(obj, path))), None)


def fb_post(data, post_id):
    """
    The post itself, from its page. The one whose number is in the link wins. Links often carry a code that is
    different each time, so otherwise it's the first one: the page starts with the post, then what's around it.
    """
    posts = []
    for block in data:
        for obj in walk(block, OTHERS):
            att = obj.get('attachments')
            if not isinstance(att, list):
                continue
            photos, videos = fb_media(att)
            names = [n['__typename'] for n in walk(att, OTHERS) if str(n.get('__typename')).endswith('Renderer')]
            posts.append({
                'number': str(obj.get('post_id') or ''), 'parts': len(list(fb_parts(att))), 'photos': photos, 'videos': videos, 'kinds': list(dict.fromkeys(names)),
                'known': post_id == str(obj.get('post_id')) or any(
                    post_id in str(obj.get(k)) for k in ('wwwURL', 'permalink_url', 'url')),
                'count': max((int_or_none(traverse_obj(n, ('all_subattachments', 'count'))) or 0 for n in walk(att, OTHERS)), default=0),
                'set': next((n['mediaset_token'] for n in walk(att, OTHERS) if isinstance(n.get('mediaset_token'), str)), None),
            })
    if not posts:
        return None
    full = [p for p in posts if p['photos'] or p['videos']]
    main = next((p for p in full if p['known']), None) or next(iter(full), None) or posts[0]
    for p in posts:  # the same post is described more than once, not always completely
        if p is not main and p['number'] and p['number'] == main['number']:
            for pid, image in p['photos'].items():
                if pid not in main['photos'] or image['area'] > main['photos'][pid]['area']:
                    main['photos'][pid] = image
            main['videos'] = {**p['videos'], **main['videos']}
            main['set'] = main['set'] or p['set']
            main['count'] = max(main['count'], p['count'])
    main['text'] = fb_first(data, 'message', 'text', {str}) or ''
    main['user'] = fb_first(data, 'actors', 0, 'name', {str})
    return main


def fb_photo_page(ie, pid, set_id=None):
    """A photo's own page has it at full size, and knows which photo comes next: (picture, next id, data)."""
    page, data = fb_open(ie, f'{FB}/photo/?fbid={pid}' + (f'&set={set_id}' if set_id else ''), pid, 'Downloading photo page')
    best = None
    for block in data:
        for obj in walk(block, ('comment', 'feedback')):
            if kind_of(obj) == 'Photo' and str(obj.get('id')) == str(pid):
                image = fb_image(obj)
                if image and (best is None or image['area'] > best['area']):
                    best = image
    if not best:
        if 'CometErrorRoot.react' in page:
            raise ExtractorError('HTTP Error 429: Facebook is limiting requests for now', expected=True)
        raise settled('login', 'the photo is private, or it was removed')
    return best, fb_first(data, 'nextMediaAfterNodeId', 'id', {str}), data


def fb_rest(ie, photos, set_id, count):
    """A post's page lists its first photos only. The others are reached one from the other."""
    if not set_id or not photos or count <= len(photos):
        return photos
    until = time.time() + PATIENCE
    try:
        following = fb_photo_page(ie, list(photos)[-1], set_id)[1]
        while following and following not in photos and len(photos) < min(count, MAX_PHOTOS) and time.time() < until:
            picture, after, _ = fb_photo_page(ie, following, set_id)
            photos[following], following = picture, after
    except ExtractorError as e:
        ie.report_warning(f'{len(photos)} of {count} photos: {e}')
    return photos


def fb_items(photos):
    return [photo_item(pid, p['url'], p['width'], p['height']) for pid, p in photos.items()]


class _AswanyFacebookIE(FacebookIE, plugin_name='aswany'):
    _page = None

    def _download_webpage(self, url_or_request, video_id, *args, **kwargs):
        page, self._page = self._page, None
        if page is None and isinstance(url_or_request, str):
            page = KEPT.pop(url_or_request, None)
        return page if page is not None else super()._download_webpage(url_or_request, video_id, *args, **kwargs)

    def _with_page(self, url, page):
        """What yt-dlp makes of a page we already have."""
        self._page = page
        try:
            return super()._real_extract(url)
        finally:
            self._page = None

    def _clip(self, vid, node):
        """A video from a place where yt-dlp doesn't look, like the cards of an ad: shown to it as a page of its own."""
        info = {}
        block = {'require': [['RelayPrefetchedStreamCache', 'next', [], ['', {'__bbox': {'result': {'data': {'video': node}}}}]]]}
        try:
            info = self._with_page(f'{FB}/watch/?v={vid}', f'<script type="application/json" data-sjs>{json.dumps(block)}</script>')
        except ExtractorError as e:
            self.write_debug(f'video {vid}: {e}')
        return {**info, 'id': vid} if info.get('formats') else None

    def _real_extract(self, url):
        if not re.search(r'/posts/|/permalink|story_fbid=|/groups/', url):
            return super()._real_extract(url)
        pid = self._match_id(url)
        page, data = fb_open(self, url.replace('://m.facebook.com/', '://www.facebook.com/'), pid, 'Downloading post')
        post = fb_post(data, pid)
        self.write_debug('post: ' + json.dumps({
            k: len(v) if isinstance(v, dict) else v for k, v in (post or {}).items() if k not in ('text', 'user', 'number')}))
        if not post:
            if any(w in page for w in ("This content isn't available", 'CometErrorRoot.react', 'login_form')):
                raise settled('login', 'the post is private, or it was removed')
            return self._with_page(url, page)
        if not post['videos'] and not post['photos']:
            if post['kinds']:
                raise settled('unknown', f'kind of post: {", ".join(post["kinds"])}')
            raise settled('empty', 'this post has no photos or videos')

        videos = []
        if post['videos']:
            try:
                videos = videos_of(self._with_page(url, page))
            except ExtractorError:
                videos = []
            if not videos or post['parts'] > 1:
                have = {str(v.get('id')) for v in videos}
                videos += filter(None, (self._clip(vid, node) for vid, node in post['videos'].items() if vid not in have))
            if not videos and not post['photos']:
                vid = next(iter(post['videos']))
                return self.url_result(f'{FB}/watch/?v={vid}', FacebookIE, vid)
            if not post['photos']:
                return videos[0] if len(videos) == 1 else as_post(self, pid, videos, post['text'], post['user'], post['text'])
        photos = fb_rest(self, post['photos'], post['set'], post['count'])
        return {
            **as_post(self, pid, videos + fb_items(photos), post['text'], post['user'], post['text']),
            'playlist_count': max(post['count'], len(videos) + len(photos)),
        }


class AswanyFacebookPhotoIE(InfoExtractor):
    IE_NAME = 'facebook:photo'
    _VALID_URL = r'''(?x)https?://(?:[\w-]+\.)?facebook\.com/(?:
        photo(?:\.php)?/?\?(?:[^\#]*?&)?fbid=|
        (?!media/)[^/?\#]+/photos/(?:[^/?\#]+/)*
    )(?P<id>\d+)'''

    def _real_extract(self, url):
        pid = self._match_id(url)
        picture, _, data = fb_photo_page(self, pid, traverse_obj(parse_qs(url), ('set', 0)))
        text = fb_first(data, 'message', 'text', {str})
        return as_post(self, pid, fb_items({pid: picture}), text, fb_first(data, 'owner', 'name', {str}), text)


class AswanyFacebookAlbumIE(InfoExtractor):
    IE_NAME = 'facebook:album'
    _VALID_URL = r'https?://(?:[\w-]+\.)?facebook\.com/media/set/?\?(?:[^#]*?&)?set=(?P<id>[\w.-]+)'

    def _real_extract(self, url):
        set_id = self._match_id(url)
        page, data = fb_open(self, f'{FB}/media/set/?set={set_id}', set_id, 'Downloading album')
        ids = []
        for block in data:
            for obj in walk(block, ('comment', 'feedback')):
                if isinstance(obj.get('mediaset'), dict):
                    ids += [str(n['id']) for n in walk(obj['mediaset'], OTHERS) if kind_of(n) == 'Photo' and n.get('id')]
        ids = list(dict.fromkeys(ids))
        if not ids:
            raise settled('login', 'the album is private, or it was removed')
        photos = {ids[0]: fb_photo_page(self, ids[0], set_id)[0]}
        photos = fb_rest(self, photos, set_id, MAX_PHOTOS)
        return as_post(self, set_id, fb_items(photos), fb_first(data, 'mediaset', 'title', 'text', {str}),
                       fb_first(data, 'mediaset', 'owner', 'name', {str}))


class AswanyFacebookShareIE(InfoExtractor):
    IE_NAME = 'facebook:share'
    _VALID_URL = r'''(?x)https?://(?:
        (?:(?:[\w-]+\.)?facebook\.com/share|fb\.watch|fb\.me)/(?:\w/)?(?P<id>[\w-]+)|
        (?:[\w-]+\.)?facebook\.com/groups/[^/?\#]+/?\?(?:[^\#]*?&)?multi_permalinks=(?P<post>\d+)
    )'''

    def _real_extract(self, url):
        share_id, page, real = self._match_valid_url(url).group('id'), None, url
        if share_id:
            page, urlh = self._download_webpage_handle(url, share_id, 'Following the link')
            real = urlh.url
        if self.suitable(real) and page:  # not a redirect: the address is inside the page
            real, page = unescapeHTML(self._search_regex(
                (r'<link[^>]+rel="canonical"[^>]+href="([^"]+)"', r'<meta[^>]+property="og:url"[^>]+content="([^"]+)"'),
                page, 'post address', default='')) or real, None
        parsed = urllib.parse.urlparse(real)
        if re.match(LOGIN, parsed.path):
            page = None
            behind = traverse_obj(parse_qs(real), ('next', 0, {url_or_none})) or ''
            if 'facebook.com/' in behind:  # the login page says where the link goes, and that page may be public
                parsed = urllib.parse.urlparse(behind)
        query = dict(urllib.parse.parse_qsl(parsed.query))
        path = parsed.path
        if query.get('multi_permalinks'):
            path = f'{path.rstrip("/")}/permalink/{query["multi_permalinks"].split(",")[0]}/'
        # Only what identifies the post; the rest is tracking
        keep = {k: v for k, v in query.items() if k in ('v', 'fbid', 'set', 'story_fbid', 'id', 'video_id')}
        clean = parsed._replace(path=path, query=urllib.parse.urlencode(keep), fragment='').geturl()
        if self.suitable(clean) or re.match(LOGIN, path):
            raise settled('login', 'Facebook shows this only to logged-in users')
        if page:
            KEPT[clean] = page
        self.to_screen(f'It is {clean}')
        return self.url_result(clean)


# ------------------------------------------------------------------ X

class _AswanyTwitterIE(TwitterIE, plugin_name='aswany'):
    _kept = (None, None)

    def _extract_status(self, twid):
        if self._kept[0] != twid:
            self._kept = (twid, super()._extract_status(twid))
        return self._kept[1]

    def _real_extract(self, url):
        twid = self._match_valid_url(url).group('id')
        status = self._extract_status(twid)
        media = traverse_obj(status, ((None, 'quoted_status'), ('extended_entities', 'entities'), 'media', {list}, any)) or []
        items = []
        for m in media:
            pic = url_or_none(m.get('media_url_https')) if m.get('type') == 'photo' else None
            if not pic:
                continue
            base, _, ext = pic.rpartition('.')
            items.append(photo_item(
                m.get('id_str') or len(items) + 1, f'{base}?format={ext}&name=orig' if ext in ('jpg', 'png', 'webp') else pic,
                traverse_obj(m, ('original_info', 'width')), traverse_obj(m, ('original_info', 'height'))))
        if not items:
            return super()._real_extract(url)
        videos = []
        if len(items) < len(media):
            try:
                videos = [v for v in videos_of(super()._real_extract(url)) if v.get('formats')]
            except ExtractorError as e:  # the link points at one of the photos
                self.write_debug(f'only the photos: {e}')
        text = re.sub(r'\s*https://t\.co/\w+', '', status.get('full_text') or status.get('text') or '')
        return as_post(self, twid, videos + items, text, traverse_obj(status, ('user', 'name', {str})), text)


# ------------------------------------------------------------------ Reddit

class _AswanyRedditIE(RedditIE, plugin_name='aswany'):
    _post = None

    def _download_json(self, url_or_request, *args, **kwargs):
        data = super()._download_json(url_or_request, *args, **kwargs)
        self._post = traverse_obj(data, (0, 'data', 'children', 0, 'data', {dict})) or self._post
        return data

    def _real_extract(self, url):
        self._post = None
        try:
            info = super()._real_extract(url)
        except ExtractorError:
            if not self._post:
                raise
            info = None
        post = traverse_obj(self._post, ('crosspost_parent_list', 0, {dict})) or self._post or {}
        items = []
        meta = post.get('media_metadata') or {}
        for mid in traverse_obj(post, ('gallery_data', 'items', ..., 'media_id', {str})) or list(meta):
            src = traverse_obj(meta, (mid, 's', {dict})) or {}
            pic = url_or_none(unescapeHTML(src.get('gif') or src.get('u') or ''))
            if pic:
                items.append(photo_item(mid, pic, src.get('x'), src.get('y')))
        direct = url_or_none(post.get('url_overridden_by_dest') or post.get('url'))
        if not items and direct and re.search(r'\.(?:jpe?g|png|gif|webp)(?:\?|$)', direct):
            items.append(photo_item(post.get('id') or 'photo', direct,
                                    traverse_obj(post, ('preview', 'images', 0, 'source', 'width')),
                                    traverse_obj(post, ('preview', 'images', 0, 'source', 'height'))))
        if items:
            videos = [v for v in videos_of(info or {}) if v.get('formats')]
            return as_post(self, post.get('id') or 'post', videos + items, post.get('title'), post.get('author'), post.get('selftext'))
        if info is None:
            raise settled('empty', 'this post has no photos or videos')
        return info


class AswanyRedditGalleryIE(InfoExtractor):
    IE_NAME = 'reddit:gallery'
    _VALID_URL = r'https?://(?:(?:\w+\.)?reddit\.com/gallery|redd\.it)/(?P<id>[a-z0-9]+)'

    def _real_extract(self, url):
        return self.url_result(f'https://www.reddit.com/comments/{self._match_id(url)}')


# ------------------------------------------------------------------ Pinterest

def pin_photo(pid, images, **info):
    """A photo with its smaller copies, leaving out the sizes Pinterest crops. None if there are no pictures."""
    sizes = [i for i in (images or {}).values() if isinstance(i, dict) and url_or_none(i.get('url'))]
    sizes.sort(key=lambda i: ('/originals/' in i['url'], (i.get('width') or 0) * (i.get('height') or 0)), reverse=True)
    if not sizes:
        return None
    best = sizes[0]
    shape = (best.get('width') or 1) / (best.get('height') or 1)
    others = [i['url'] for i in sizes[1:] if abs((i.get('width') or 1) / (i.get('height') or 1) / shape - 1) < .03]
    if '/originals/' in best['url']:  # the original may be of another type than Pinterest says
        name, _, ext = best['url'].rpartition('.')
        others = [f'{name}.{e}' for e in ('jpg', 'png', 'webp') if e != ext] + others
    return photo_item(pid, best['url'], best.get('width'), best.get('height'), others, **info)


class _AswanyPinterestIE(PinterestIE, plugin_name='aswany'):
    def _extract_video(self, data, extract_formats=True):
        gif = traverse_obj(data, ('embed', {lambda e: e.get('src') if e.get('type') == 'gif' else None}, {url_or_none}))
        info = super()._extract_video({**data, 'embed': None} if gif else data, extract_formats)
        if not extract_formats or info.get('formats') or info.get('_type') == 'url_transparent':
            return info
        pid = info['id']
        title = info.get('title') or one_line(info.get('description')) or f'Pin {pid}'
        pages = traverse_obj(data, ((
            ('carousel_data', 'carousel_slots', ..., 'images'),
            ('story_pin_data', 'pages', ..., 'blocks', ..., 'image', 'images')), {dict}))
        items = [i for i in (pin_photo(f'{pid}-{n}', p) for n, p in enumerate(pages, 1)) if i]
        if len(items) > 1:
            return as_post(self, pid, items, title, info.get('uploader'), info.get('description'))
        about = {k: v for k, v in info.items() if k not in ('formats', 'thumbnails', 'id', 'title')}
        if gif:
            return photo_item(pid, gif, title=title, **about)
        return pin_photo(pid, data.get('images') or next(iter(pages), None), title=title, **about) or info


class AswanyPinItIE(InfoExtractor):
    IE_NAME = 'pinterest:short'
    _VALID_URL = r'https?://(?:www\.)?pin\.it/(?P<id>\w+)'

    def _real_extract(self, url):
        short = self._match_id(url)
        real = self._request_webpage(url, short, 'Following the link').url
        pin = re.search(r'/pin/(?:[\w-]+--)?(\d+)', real)
        if pin:
            return self.url_result(f'https://www.pinterest.com/pin/{pin[1]}/')
        if urllib.parse.urlparse(real).path in ('', '/') or self.suitable(real):  # sent to the home page
            raise settled('gone', 'this pin no longer exists')
        return self.url_result(real)


# ------------------------------------------------------------------ TikTok

class AswanyTikTokPhotoIE(TikTokIE):
    IE_NAME = 'tiktok:photo'
    _VALID_URL = r'https?://(?:www|m)\.tiktok\.com/(?:@(?P<user_id>[\w.-]+)?|share)/photo/(?P<id>\d+)'
    _TESTS = []

    def _real_extract(self, url):
        pid, user = self._match_valid_url(url).group('id', 'user_id')
        data, status = self._extract_web_data_and_status(self._create_url(user, pid), pid)
        items = []
        for n, img in enumerate(traverse_obj(data, ('imagePost', 'images', ..., {dict})), 1):
            pic = traverse_obj(img, ('imageURL', 'urlList', ..., {url_or_none}, any))
            if pic:
                items.append(photo_item(f'{pid}-{n}', pic, img.get('imageWidth'), img.get('imageHeight')))
        if not items:
            raise ExtractorError(f'TikTok did not return this post (status {status}). It may be private: log in and try again', expected=True)
        title = one_line(data.get('desc')) or f'TikTok {pid}'
        song = traverse_obj(data, ('music', 'playUrl', {url_or_none}))
        if song:
            items.append({
                'id': f'{pid}-audio', 'title': title, 'formats': [{
                    'url': song, 'format_id': 'audio', 'ext': 'mp3', 'vcodec': 'none', 'acodec': 'mp3',
                    'http_headers': {'Referer': 'https://www.tiktok.com/'},
                }],
            })
        return as_post(self, pid, items, title, traverse_obj(data, ('author', 'uniqueId', {str})), data.get('desc'))
