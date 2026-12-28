"""
Aswany Downloader's add-on for the engine (yt-dlp).

yt-dlp looks for videos: a post that is only pictures ends with "no video found", and a post that mixes both
loses its pictures. The classes here add the pictures, at full size, for the sites people share the most.

Every photo is returned as an item with no formats, media_type "photo", and its address in "thumbnails".
If a newer engine changes something this file needs, yt-dlp reports it and carries on without the add-on.
"""
import concurrent.futures
import json
import re
import urllib.parse

from yt_dlp.extractor.common import InfoExtractor
from yt_dlp.extractor.facebook import FacebookIE
from yt_dlp.extractor.pinterest import PinterestIE
from yt_dlp.extractor.reddit import RedditIE
from yt_dlp.extractor.tiktok import TikTokIE
from yt_dlp.extractor.twitter import TwitterIE
from yt_dlp.utils import ExtractorError, int_or_none, parse_qs, traverse_obj, unescapeHTML, url_or_none

MAX_PHOTOS = 60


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


def photo_item(pid, url, width=None, height=None, **info):
    return {
        **info,
        'id': str(pid),
        'media_type': 'photo',
        'formats': [],
        'thumbnails': [{'url': url, 'width': int_or_none(width), 'height': int_or_none(height)}],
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
# Parts of a post that hold other people's pictures
NOT_THE_POST = ('comment', 'feedback', 'actors', 'owner', 'profile', 'ufi')


def fb_open(ie, url, pid, note):
    """The page and where it really is. Raises when Facebook asks for a login instead of showing it."""
    page, urlh = ie._download_webpage_handle(url, pid, note)
    if re.match(r'/(?:login|checkpoint)\b', urllib.parse.urlparse(urlh.url).path):
        raise ExtractorError('login required: Facebook shows this only to logged-in users', expected=True)
    return page, urlh.url


def fb_data(page):
    """Facebook ships a page's content as JSON inside <script> tags."""
    for raw in re.findall(r'<script type="application/json"[^>]*>({.*?})</script>', page):
        try:
            yield json.loads(raw)
        except ValueError:
            continue


def is_photo(node):
    return 'Photo' in (node.get('__typename'), node.get('__isMedia')) and str(node.get('id') or '').isdigit()


def fb_image(node):
    """The largest picture listed for a photo, and the size of the original when it's mentioned."""
    best, full = None, 0
    for obj in walk(node, ('story', 'owner', 'comment', 'feedback', 'profile', 'placeholder', 'blur', 'icon')):
        w, h = int_or_none(obj.get('width')) or 0, int_or_none(obj.get('height')) or 0
        full = max(full, w * h)
        uri = url_or_none(obj.get('uri'))
        if uri and (best is None or w * h > best['width'] * best['height']):
            best = {'url': uri, 'width': w, 'height': h}
    return best, full


def fb_photos(node, into):
    """Collects the photos inside node: {id: {url, width, height, full}}, keeping the larger copy of each."""
    for obj in walk(node, NOT_THE_POST):
        if not is_photo(obj):
            continue
        best, full = fb_image(obj)
        old = into.get(obj['id'])
        if old is None:
            into[obj['id']] = {**(best or {'url': None, 'width': 0, 'height': 0}), 'full': full}
            continue
        old['full'] = max(old['full'], full)
        if best and best['width'] * best['height'] > old['width'] * old['height']:
            old.update(best)
    return into


def fb_text(node):
    return traverse_obj(node, ('message', 'text', {str})) or ''


def fb_post(page, post_id):
    """
    Finds the post itself in its page: {photos, video, count, set, text, user}, or None if it isn't there.
    The page may hold other posts too, so the one whose number is in the link wins, then the first one.
    """
    posts = []
    for data in fb_data(page):
        for obj in walk(data, NOT_THE_POST):
            att = obj.get('attachments')
            known = str(obj.get('post_id') or '') == post_id or post_id in str(obj.get('wwwURL') or obj.get('url') or '')
            if not isinstance(att, list) or not (att or known):
                continue
            nodes = list(walk(att, NOT_THE_POST))
            posts.append({
                'known': known,
                'photos': fb_photos(att, {}),
                'video': any(n.get('__typename') == 'Video' or n.get('__isMedia') == 'Video' for n in nodes),
                'count': max((int_or_none(traverse_obj(n, ('all_subattachments', 'count'))) or 0 for n in nodes), default=0),
                'set': next((n['mediaset_token'] for n in nodes if isinstance(n.get('mediaset_token'), str)), None),
                'post_id': str(obj.get('post_id') or ''),
                'text': fb_text(obj),
                'user': traverse_obj(obj, ('actors', 0, 'name', {str})),
            })
    if not posts:
        return None
    main = next((p for p in posts if p['known'] and (p['photos'] or p['video'])), None) \
        or next((p for p in posts if p['photos'] or p['video']), None) or posts[0]
    # The same post is described in several places of the page: put the pieces together
    for p in posts:
        if p is main or not (set(p['photos']) & set(main['photos']) or p['post_id'] and p['post_id'] == main['post_id']):
            continue
        for pid, photo in p['photos'].items():
            old = main['photos'].setdefault(pid, photo)
            if photo['width'] * photo['height'] > old['width'] * old['height']:
                old.update({k: photo[k] for k in ('url', 'width', 'height')})
        for k in ('text', 'user', 'set', 'post_id'):
            main[k] = main[k] or p[k]
        main['count'] = max(main['count'], p['count'])
        main['video'] = main['video'] or p['video']
    if not main['text'] or not main['user']:
        for data in fb_data(page):
            for obj in walk(data, ('comment', 'feedback')):
                main['text'] = main['text'] or fb_text(obj)
                main['user'] = main['user'] or traverse_obj(obj, ('actors', 0, 'name', {str}))
            if main['text'] and main['user']:
                break
    return main


def fb_layout(page, post_id):
    """How the page is built, for the "copy details" text: names of fields, kinds and sizes, never what's in them."""
    def paths(node, at=''):
        if isinstance(node, dict):
            if url_or_none(node.get('uri')):
                yield f'{at}.uri({node.get("width")}x{node.get("height")})'
            for k, v in node.items():
                if isinstance(v, (dict, list)):
                    kind = v.get('__typename') if isinstance(v, dict) else None
                    yield from paths(v, f'{at}.{k}' + (f'<{kind}>' if kind else ''))
        elif isinstance(node, list):
            for v in node:
                yield from paths(v, f'{at}[]')

    queries = re.findall(r'"adp_(\w+?)RelayPreloader', page)
    out = {'queries': list(dict.fromkeys(queries)), 'posts': []}
    for data in fb_data(page):
        for obj in walk(data, ('comment', 'feedback')):
            if isinstance(obj.get('attachments'), list) and obj['attachments'] and len(out['posts']) < 4:
                found = {}
                for path in paths(obj['attachments']):
                    found[path] = found.get(path, 0) + 1
                out['posts'].append([obj.get('__typename'), sorted(k for k in obj if 'url' in k.lower() or 'id' in k.lower()), found])
    return json.dumps(out)


def fb_photo_page(ie, pid, set_id=None):
    """A photo's own page has it at full size, and knows which photo comes next: (photo, next id, text, user)."""
    page, _ = fb_open(ie, f'{FB}/photo/?fbid={pid}' + (f'&set={set_id}' if set_id else ''), pid, 'Downloading photo page')
    found, following, text, user = {}, None, '', None
    for data in fb_data(page):
        for obj in walk(data, ('comment', 'feedback')):
            if is_photo(obj) and str(obj['id']) == str(pid):
                fb_photos({'photo': obj}, found)
                text = text or fb_text(obj)
                user = user or traverse_obj(obj, ('owner', 'name', {str}))
            following = following or traverse_obj(obj, ('nextMediaAfterNodeId', 'id', {str}))
    photo = found.get(str(pid))
    if not photo or not photo['url']:
        if 'CometErrorRoot.react' in page:
            raise ExtractorError('HTTP Error 429: Facebook is limiting requests for now', expected=True)
        raise ExtractorError('This photo does not exist or is private', expected=True)
    return photo, following, text, user


def fb_full_size(ie, photos, set_id, count=0):
    """Replaces small copies with the full-size photo, and fetches the photos the post's page didn't list."""
    def full(pid):
        p = photos[pid]
        if p['url'] and (max(p['width'], p['height']) >= 2048 or p['full'] and p['width'] * p['height'] >= p['full']):
            return None
        try:
            return fb_photo_page(ie, pid, set_id)
        except ExtractorError as e:
            ie.write_debug(f'photo {pid}: {e}')
            return None

    ids = list(photos)
    last = None
    with concurrent.futures.ThreadPoolExecutor(4) as pool:
        for pid, got in zip(ids, pool.map(full, ids)):
            if got and got[0]['width'] * got[0]['height'] >= photos[pid]['width'] * photos[pid]['height']:
                photos[pid].update(got[0])
            last = got or last if pid != ids[-1] else got
    if set_id and count > len(photos):
        try:
            following = (last or fb_photo_page(ie, ids[-1], set_id))[1]
            while following and following not in photos and len(photos) < min(count, MAX_PHOTOS):
                photo, after, _, _ = fb_photo_page(ie, following, set_id)
                photos[following], following = photo, after
        except ExtractorError as e:
            ie.report_warning(f'Got {len(photos)} of {count} photos: {e}')
    return {pid: p for pid, p in photos.items() if p['url']}


def fb_items(photos):
    return [photo_item(pid, p['url'], p['width'], p['height']) for pid, p in photos.items()]


class _AswanyFacebookIE(FacebookIE, plugin_name='aswany'):
    _page = None

    def _download_webpage(self, url_or_request, video_id, *args, **kwargs):
        page, self._page = self._page, None
        return page if page is not None else super()._download_webpage(url_or_request, video_id, *args, **kwargs)

    def _real_extract(self, url):
        if url.startswith('facebook:') or '/watchparty/' in url:
            return super()._real_extract(url)
        pid = self._match_id(url)
        page, _ = fb_open(self, url.replace('://m.facebook.com/', '://www.facebook.com/'), pid, 'Downloading post')
        post = fb_post(page, pid)
        self.write_debug('post: ' + (json.dumps({
            'photos': len(post['photos']), 'video': post['video'], 'count': post['count'], 'known': post['known'],
            'set': bool(post['set'])}) if post else 'not in the page'))

        self.write_debug('post: ' + fb_layout(page, pid))

        videos = None
        if not post or post['video'] or not post['photos']:
            self._page = page  # yt-dlp needs the same page: no need to download it twice
            try:
                videos = super()._real_extract(url)
            except ExtractorError:
                if post and not post['photos']:
                    raise ExtractorError('nothing to download: this post has no photos or videos', expected=True)
                if not post:
                    if "This content isn't available" in page or 'CometErrorRoot.react' in page:
                        raise ExtractorError('login required: the post is private, or it was removed', expected=True)
                    raise
            finally:
                self._page = None
            if not post or not post['photos']:
                return videos

        set_id = post['set'] or (f'pcb.{post["post_id"]}' if post['post_id'] else None)
        items = fb_items(fb_full_size(self, post['photos'], set_id, post['count']))
        return as_post(self, pid, (videos_of(videos) if videos else []) + items, post['text'], post['user'], post['text'])


class AswanyFacebookPhotoIE(InfoExtractor):
    IE_NAME = 'facebook:photo'
    _VALID_URL = r'''(?x)https?://(?:[\w-]+\.)?facebook\.com/(?:
        photo(?:\.php)?/?\?(?:[^\#]*?&)?fbid=|
        (?!media/)[^/?\#]+/photos/(?:[^/?\#]+/)*
    )(?P<id>\d+)'''

    def _real_extract(self, url):
        pid = self._match_id(url)
        set_id = traverse_obj(parse_qs(url), ('set', 0))
        photo, _, text, user = fb_photo_page(self, pid, set_id)
        return as_post(self, pid, fb_items({pid: photo}), text, user, text)


class AswanyFacebookAlbumIE(InfoExtractor):
    IE_NAME = 'facebook:album'
    _VALID_URL = r'https?://(?:[\w-]+\.)?facebook\.com/media/set/?\?(?:[^#]*?&)?set=(?P<id>[\w.-]+)'

    def _real_extract(self, url):
        set_id = self._match_id(url)
        page, _ = fb_open(self, f'{FB}/media/set/?set={set_id}', set_id, 'Downloading album')
        photos, title, user = {}, '', None
        for data in fb_data(page):
            for obj in walk(data, ('comment', 'feedback')):
                if isinstance(obj.get('mediaset'), dict):
                    fb_photos(obj['mediaset'], photos)
                    title = title or traverse_obj(obj, ('mediaset', 'title', 'text', {str})) or ''
                    user = user or traverse_obj(obj, ('mediaset', 'owner', 'name', {str}))
        if not photos:
            raise ExtractorError('login required: the album is private, or it was removed', expected=True)
        photos = fb_full_size(self, photos, set_id, MAX_PHOTOS)
        return as_post(self, set_id, fb_items(photos), title, user)


class AswanyFacebookShareIE(InfoExtractor):
    IE_NAME = 'facebook:share'
    _VALID_URL = r'https?://(?:(?:[\w-]+\.)?facebook\.com/share|fb\.watch|fb\.me)/(?:\w/)?(?P<id>[\w-]+)'

    def _real_extract(self, url):
        share_id = self._match_id(url)
        urlh = self._request_webpage(url, share_id, 'Following the link')
        real = urlh.url
        if self.suitable(real):  # not a redirect: the address is inside the page
            page = self._webpage_read_content(urlh, url, share_id)
            real = unescapeHTML(self._search_regex(
                (r'<link[^>]+rel="canonical"[^>]+href="([^"]+)"', r'<meta[^>]+property="og:url"[^>]+content="([^"]+)"'),
                page, 'post address', default='')) or real
        parsed = urllib.parse.urlparse(real)
        if re.match(r'/(?:login|checkpoint)\b', parsed.path):
            real = traverse_obj(parse_qs(real), ('next', 0)) or real
            parsed = urllib.parse.urlparse(real)
        if self.suitable(real) or re.match(r'/(?:login|checkpoint)\b', parsed.path):
            raise ExtractorError('login required: Facebook shows this only to logged-in users', expected=True)
        # Only what identifies the post; the rest is tracking
        query = [(k, v) for k, v in urllib.parse.parse_qsl(parsed.query)
                 if k in ('v', 'fbid', 'set', 'story_fbid', 'id', 'video_id', 'multi_permalinks')]
        clean = parsed._replace(query=urllib.parse.urlencode(query), fragment='').geturl()
        self.to_screen(f'{share_id}: {clean}')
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
        videos = videos_of(super()._real_extract(url)) if len(items) < len(media) else []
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
            return as_post(self, post.get('id') or 'post', items, post.get('title'), post.get('author'), post.get('selftext'))
        if info is None:
            raise ExtractorError('nothing to download: this post has no photos or videos', expected=True)
        return info


class AswanyRedditGalleryIE(InfoExtractor):
    IE_NAME = 'reddit:gallery'
    _VALID_URL = r'https?://(?:(?:\w+\.)?reddit\.com/gallery|redd\.it)/(?P<id>[a-z0-9]+)'

    def _real_extract(self, url):
        return self.url_result(f'https://www.reddit.com/comments/{self._match_id(url)}')


# ------------------------------------------------------------------ Pinterest

class _AswanyPinterestIE(PinterestIE, plugin_name='aswany'):
    def _extract_video(self, data, extract_formats=True):
        def largest(images):
            all_sizes = [i for i in (images or {}).values() if isinstance(i, dict) and url_or_none(i.get('url'))]
            return max(all_sizes, key=lambda i: (i.get('width') or 0) * (i.get('height') or 0), default=None)

        gif = traverse_obj(data, ('embed', {lambda e: e.get('src') if e.get('type') == 'gif' else None}, {url_or_none}))
        info = super()._extract_video({**data, 'embed': None} if gif else data, extract_formats)
        if not extract_formats or info.get('formats') or info.get('_type') == 'url_transparent':
            return info
        pages = [
            largest(i) for i in traverse_obj(data, (
                (('carousel_data', 'carousel_slots', ..., 'images'),
                 ('story_pin_data', 'pages', ..., 'blocks', ..., 'image', 'images')), {dict}))]
        items = [photo_item(f'{info["id"]}-{n}', p['url'], p.get('width'), p.get('height')) for n, p in enumerate(filter(None, pages), 1)]
        if len(items) > 1:
            return as_post(self, info['id'], items, info.get('title') or info.get('description'), info.get('uploader'), info.get('description'))
        best = {'url': gif} if gif else largest(data.get('images')) or (items[0]['thumbnails'][0] if items else None)
        if not best:
            return info
        return {**photo_item(info['id'], best['url'], best.get('width'), best.get('height')),
                **{k: v for k, v in info.items() if k not in ('formats', 'thumbnails')},
                'title': info.get('title') or one_line(info.get('description')) or f'Pin {info["id"]}'}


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
            raise ExtractorError(f'TikTok did not return this post (status {status}); login required if it is private', expected=True)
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
