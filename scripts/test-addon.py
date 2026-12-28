#!/usr/bin/env python3
"""
Checks the engine add-on (app/src/main/assets/addon/aswany.py) against made-up pages, without the internet.
Runs before every build, with the engine that's about to be bundled: if a new engine breaks the add-on, the build
stops here instead of the photos quietly disappearing from the app.

    bash scripts/fetch-engine.sh && python3 scripts/test-addon.py
"""
import io
import json
import os
import shutil
import sys
import tempfile
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(ROOT, 'app/src/main/assets/engine/yt-dlp'))

import yt_dlp  # noqa: E402
from yt_dlp.globals import plugin_dirs, plugin_ies, plugin_ies_overrides  # noqa: E402
from yt_dlp.networking import Response  # noqa: E402

PLUGINS = tempfile.mkdtemp()
_dir = os.path.join(PLUGINS, 'aswany/yt_dlp_plugins/extractor')
os.makedirs(_dir)
shutil.copy(os.path.join(ROOT, 'app/src/main/assets/addon/aswany.py'), _dir)
plugin_dirs.value = [PLUGINS]


class Quiet:
    def __init__(self): self.lines = []
    def debug(self, m): self.lines.append(m)
    info = warning = error = debug


def engine(pages):
    """The engine with a fake internet: {start of address: text, (address it leads to, text), or an int = HTTP error}."""
    ydl = yt_dlp.YoutubeDL({'logger': Quiet(), 'ignore_no_formats_error': True, 'verbose': True, 'extractor_retries': 0, 'retries': 0})
    ydl.asked = []

    def urlopen(req):
        url = req if isinstance(req, str) else req.url
        ydl.asked.append(url)
        for start, answer in sorted(pages.items(), key=lambda p: -len(p[0])):
            if url.startswith(start):
                final, text = answer if isinstance(answer, tuple) else (url, answer)
                return Response(io.BytesIO(text.encode()), final, {'Content-Type': 'text/html; charset=utf-8'}, 200)
        raise yt_dlp.networking.exceptions.HTTPError(Response(io.BytesIO(b''), url, {}, 404))
    ydl.urlopen = urlopen
    return ydl


def look(url, pages):
    ydl = engine(pages)
    return ydl.sanitize_info(ydl.extract_info(url, download=False)), ydl


def fb(*datas, extra=''):
    blocks = ''.join(
        '<script type="application/json" data-content-len="1" data-sjs>%s</script>' % json.dumps(
            {'require': [['ScheduledServerJS', 'handle', None, [{'__bbox': {'require': [
                ['RelayPrefetchedStreamCache', 'next', [], ['adp_CometSinglePostDialogContentQueryRelayPreloader_1', {
                    '__bbox': {'complete': True, 'result': {'data': d}}}]]]}}]]]}) for d in datas)
    return f'<html><head><title>x</title></head><body>{blocks}{extra}</body></html>'


def story(number, attachments, text='Hello from the page', user='Some Page', comments=()):
    return {'node': {'__typename': 'Story', 'post_id': number, 'comet_sections': {
        'content': {'story': {
            '__typename': 'Story', 'post_id': number, 'attachments': attachments, 'message': {'text': text},
            'actors': [{'__typename': 'User', 'name': user, 'profile_picture': {'uri': 'https://scontent.x/me.jpg', 'width': 9000, 'height': 9000}}]}},
        'feedback': {'story': {'comment_list_renderer': {'comments': [{'attachments': list(comments)}]}}}}}}


def photo(pid, small=590, big=2048):
    media = {'__typename': 'Photo', '__isMedia': 'Photo', 'id': str(pid),
             'image': {'uri': f'https://scontent.x/{pid}-small.jpg', 'width': small, 'height': small},
             'owner': {'__typename': 'User', 'profile_picture': {'uri': 'https://scontent.x/owner.jpg', 'width': 9999, 'height': 9999}}}
    if big:
        media['viewer_image'] = {'uri': f'https://scontent.x/{pid}-big.jpg', 'width': big, 'height': big}
    return {'media': media}


def album(ids, count=None, **kw):
    return [{'mediaset_token': 'pcb.1', 'styles': {'__typename': 'StoryAttachmentAlbumStyleRenderer', 'attachment': {
        'mediaset_token': 'pcb.1', 'all_subattachments': {'count': count or len(ids), 'nodes': [photo(i, **kw) for i in ids]}}}}]


def video(vid):
    return {'__typename': 'Video', 'id': str(vid), 'playable_url': f'https://video.x/{vid}.mp4', 'playable_url_quality_hd': None,
            'thumbnailImage': {'uri': f'https://scontent.x/cover-{vid}.jpg'}}


def photo_page(pid, following=None):
    return fb({'currMedia': {**photo(pid)['media'], 'message': {'text': 'One photo'}},
               'nextMediaAfterNodeId': {'__typename': 'Photo', 'id': str(following)} if following else None})


def pictures(info):
    return [e['thumbnails'][-1]['url'].rsplit('/', 1)[-1] for e in info['entries'] if e.get('media_type') == 'photo']


POST = 'https://www.facebook.com/somepage/posts/30375072258743405'
LOGIN = ('https://www.facebook.com/login/?next=x', '<html>login</html>')


class Facebook(unittest.TestCase):
    def test_album_full_size(self):
        info, _ = look(POST, {POST: fb(story('30375072258743405', album([1, 2, 3], ), comments=album([77])))})
        self.assertEqual(pictures(info), ['1-big.jpg', '2-big.jpg', '3-big.jpg'])
        self.assertEqual((info['title'], info['uploader']), ('Hello from the page', 'Some Page'))

    def test_one_photo(self):
        att = [{'styles': {'__typename': 'StoryAttachmentPhotoStyleRenderer', 'attachment': photo(5)}}]
        info, _ = look(POST, {POST: fb(story('30375072258743405', att))})
        self.assertEqual(pictures(info), ['5-big.jpg'])

    def test_ad_with_product_cards(self):
        def card(n):
            media = {'__typename': 'DynamicFeedAdAttachmentMedia', 'image': {'uri': f'https://external.x/{n}?stp=dst-jpg_p100x100_q75'}}
            large = {'__typename': 'DynamicFeedAdAttachmentMedia', 'image': {'uri': f'https://external.x/{n}?stp=dst-jpg_p720x720_q75'}}
            return {'media': media, 'title': 'Product', 'multi_share_media_card_renderer': {
                '__typename': 'StoryAttachmentMultiShareImageCardRenderer', 'attachment': {'media': large}}}
        att = [{'styles': {'__typename': 'StoryAttachmentMultiShareStyleRenderer', 'attachment': {
            'media': {'__typename': 'GenericAttachmentMedia', 'card_image': {'uri': 'https://external.x/all-in-one'}},
            'subattachments': [card(n) for n in range(10)]}}}]
        share = 'https://www.facebook.com/share/1EaycZr1yC/'
        info, ydl = look(share, {share: (POST + '/?rdid=abc&share_url=x', fb(story('30375072258743405', att)))})
        self.assertEqual(pictures(info), [f'{n}?stp=dst-jpg_p720x720_q75' for n in range(10)])
        self.assertEqual(ydl.asked, [share])  # the page that came with the link is enough

    def test_ad_with_video_cards(self):
        att = [{'styles': {'__typename': 'StoryAttachmentMultiShareStyleRenderer', 'attachment': {
            'subattachments': [{'media': video(900)}, photo(4), {'media': video(901)}]}}}]
        info, _ = look(POST, {POST: fb(story('30375072258743405', att))})
        self.assertEqual([e['formats'][0]['url'] for e in info['entries'] if e.get('formats')], ['https://video.x/900.mp4', 'https://video.x/901.mp4'])
        self.assertEqual(pictures(info), ['4-big.jpg'])

    def test_a_video_that_does_not_come_is_not_a_photo(self):
        lost = {'__typename': 'Video', 'id': '5', 'thumbnailImage': {'uri': 'https://scontent.x/cover.jpg'}}
        att = [{'styles': {'__typename': 'StoryAttachmentMultiShareStyleRenderer', 'attachment': {'subattachments': [{'media': lost}, photo(4)]}}}]
        info, _ = look(POST, {POST: fb(story('30375072258743405', att))})
        self.assertEqual((len(info['entries']), pictures(info)), (1, ['4-big.jpg']))
        watch = 'https://www.facebook.com/watch/?v=5'
        info, ydl = look(POST, {POST: fb(story('30375072258743405', [{'styles': {'attachment': {'media': lost}}}])), watch: fb({'video': video(5)})})
        self.assertEqual((info['formats'][0]['url'], ydl.asked[-1]), ('https://video.x/5.mp4', watch))

    def test_video_post_stays_as_it_was(self):
        att = [{'styles': {'__typename': 'StoryAttachmentVideoStyleRenderer', 'attachment': {'media': video(800)}}}]
        info, _ = look(POST, {POST: fb(story('30375072258743405', att))})
        self.assertEqual(info.get('_type', 'video'), 'video')
        self.assertEqual(info['formats'][0]['url'], 'https://video.x/800.mp4')

    def test_album_with_photos_and_a_video(self):
        att = album([1, 2])
        att[0]['styles']['attachment']['all_subattachments']['nodes'].insert(1, {'media': video(700)})
        info, _ = look(POST, {POST: fb(story('30375072258743405', att))})
        self.assertEqual(len([e for e in info['entries'] if e.get('formats')]), 1)
        self.assertEqual(pictures(info), ['1-big.jpg', '2-big.jpg'])

    def test_rest_of_a_long_album(self):
        p = 'https://www.facebook.com/photo/?fbid='
        info, _ = look(POST, {POST: fb(story('30375072258743405', album([1, 2], count=4))),
                              p + '2': photo_page(2, 3), p + '3': photo_page(3, 4), p + '4': photo_page(4, 1)})
        self.assertEqual(pictures(info), ['1-big.jpg', '2-big.jpg', '3-big.jpg', '4-big.jpg'])

    def test_long_album_without_login_says_how_many(self):
        info, _ = look(POST, {POST: fb(story('30375072258743405', album([1, 2], count=40))), 'https://www.facebook.com/photo/': LOGIN})
        self.assertEqual((len(info['entries']), info['playlist_count']), (2, 40))

    def test_shared_post(self):
        s = story('30375072258743405', [], text='Look at this')
        s['node']['comet_sections']['content']['story']['attached_story'] = {'post_id': '55', 'attachments': album([8])}
        self.assertEqual(pictures(look(POST, {POST: fb(s)})[0]), ['8-big.jpg'])

    def test_the_linked_post_wins(self):
        info, _ = look(POST, {POST: fb(story('111', album([50])), story('30375072258743405', album([60])))})
        self.assertEqual(pictures(info), ['60-big.jpg'])

    def test_single_photo_page(self):
        for url in ('https://www.facebook.com/photo/?fbid=9&set=a.1', 'https://www.facebook.com/photo.php?fbid=9',
                    'https://www.facebook.com/Page/photos/a.1/9', 'https://m.facebook.com/photo.php?id=3&fbid=9'):
            self.assertEqual(pictures(look(url, {'https://www.facebook.com/photo/?fbid=9': photo_page(9)})[0]), ['9-big.jpg'], url)

    def test_album_page(self):
        p = 'https://www.facebook.com/photo/?fbid='
        page = fb({'mediaset': {'title': {'text': 'Trip'}, 'media': {'edges': [{'node': photo(1, big=0)['media']}, {'node': photo(2, big=0)['media']}]}}})
        info, _ = look('https://www.facebook.com/media/set/?set=a.7&type=3', {
            'https://www.facebook.com/media/set/': page, p + '1': photo_page(1, 2), p + '2': photo_page(2, 1)})
        self.assertEqual((pictures(info), info['title']), (['1-big.jpg', '2-big.jpg'], 'Trip'))

    def test_share_links(self):
        share, watch = 'https://www.facebook.com/share/v/1abC-d/', 'https://www.facebook.com/watch/?v=800'
        page = fb({'video': video(800)})
        info, ydl = look(share, {share: (watch + '&rdid=x', page)})
        self.assertEqual((info['formats'][0]['url'], ydl.asked), ('https://video.x/800.mp4', [share]))
        info, _ = look(share, {share: ('https://www.facebook.com/login/?next=https%3A%2F%2Fwww.facebook.com%2Fsomepage%2Fposts%2F30375072258743405%2F', 'x'),
                               POST: fb(story('30375072258743405', album([1])))})
        self.assertEqual(pictures(info), ['1-big.jpg'])
        group = 'https://www.facebook.com/groups/12345/'
        info, _ = look(group + '?multi_permalinks=678&hoisted=1', {group + 'permalink/678/': fb(story('678', album([4])))})
        self.assertEqual(pictures(info), ['4-big.jpg'])

    def fails(self, url, pages, words):
        with self.assertRaises(yt_dlp.utils.DownloadError) as e:
            look(url, pages)
        self.assertIn(words, str(e.exception))

    def test_says_why(self):
        self.fails(POST, {POST: LOGIN}, 'aswany:login')
        self.fails(POST, {POST: fb({'x': 1}, extra='"title":"This content isn\'t available right now"')}, 'aswany:login')
        self.fails(POST, {POST: fb(story('30375072258743405', []))}, 'aswany:empty')
        odd = [{'styles': {'__typename': 'StoryAttachmentSomethingNewRenderer', 'attachment': {}}}]
        self.fails(POST, {POST: fb(story('30375072258743405', odd))}, 'aswany:unknown kind of post: StoryAttachmentSomethingNewRenderer')
        self.fails('https://www.facebook.com/share/p/abc/', {'https://www.facebook.com/share/': LOGIN}, 'aswany:login')


class Others(unittest.TestCase):
    def test_x_photos_and_video(self):
        from yt_dlp.extractor.twitter import TwitterIE
        original = TwitterIE.__wrapped__

        def media(n): return {'type': 'photo', 'id_str': str(n), 'media_url_https': f'https://pbs.twimg.com/media/{n}.jpg', 'original_info': {'width': 4096, 'height': 3000}}
        clip = {'type': 'video', 'id_str': '9', 'video_info': {'variants': [{'content_type': 'video/mp4', 'url': 'https://video.twimg.com/9/vid/1280x720/a.mp4', 'bitrate': 1}]}}
        for items, videos in (([media(1), media(2)], 0), ([media(1), clip], 1)):
            old = original._extract_status
            original._extract_status = lambda self, twid, items=items: {
                'full_text': 'Nice view https://t.co/abc', 'user': {'name': 'Me'}, 'extended_entities': {'media': items}, 'entities': {'urls': [{'expanded_url': 'https://elsewhere.example/'}]}}
            try:
                info, _ = look('https://x.com/a/status/123', {})
            finally:
                original._extract_status = old
            self.assertEqual(pictures(info)[0], '1?format=jpg&name=orig')
            self.assertEqual(len([e for e in info['entries'] if e.get('formats')]), videos)
            self.assertEqual(info['title'], 'Nice view')
        original._extract_status = lambda self, twid: {'full_text': 'x', 'extended_entities': {'media': [media(1), clip]}}
        try:
            info = look('https://x.com/a/status/124/photo/1', {})[0]
        finally:
            original._extract_status = old
        self.assertEqual(pictures(info), ['1?format=jpg&name=orig'])

    def test_reddit(self):
        def post(**kw): return json.dumps([{'data': {'children': [{'data': {'id': 'abc', 'title': 'Cats', 'author': 'me', 'subreddit': 'aww', **kw}}]}}])
        gallery = post(url='https://www.reddit.com/gallery/abc', gallery_data={'items': [{'media_id': 'b'}, {'media_id': 'a'}]},
                       media_metadata={m: {'e': 'Image', 'id': m, 's': {'u': f'https://preview.redd.it/{m}.jpg?width=9&amp;s=1', 'x': 9, 'y': 9}} for m in 'ab'})
        r = 'https://www.reddit.com/'
        self.assertEqual(pictures(look(r + 'gallery/abc', {r: gallery})[0]), ['b.jpg?width=9&s=1', 'a.jpg?width=9&s=1'])
        self.assertEqual(pictures(look(r + 'r/aww/comments/abc/cats/', {r: post(url='https://i.redd.it/cat.png')})[0]), ['cat.png'])

    def test_pinterest(self):
        def pin(**kw): return json.dumps({'resource_response': {'data': {
            'id': '5', 'title': 'Pin', 'domain': 'x.com', 'images': {'600x315': {'url': 'https://i.pinimg.com/600x315/a.jpg', 'width': 600, 'height': 315},
            '564x': {'url': 'https://i.pinimg.com/564x/a.jpg', 'width': 564, 'height': 752},
            'orig': {'url': 'https://i.pinimg.com/originals/a.jpg', 'width': 1200, 'height': 1600}}, **kw}}})
        url, api = 'https://www.pinterest.com/pin/5/', 'https://www.pinterest.com/resource/PinResource/'
        info, _ = look(url, {api: pin()})
        self.assertEqual((info['media_type'], [t['url'].split('.com/')[1] for t in info['thumbnails'][::-1]]),
                         ('photo', ['originals/a.jpg', 'originals/a.png', 'originals/a.webp', '564x/a.jpg']))
        info, _ = look(url, {api: pin(embed={'type': 'gif', 'src': 'https://i.pinimg.com/originals/a.gif'})})
        self.assertEqual(info['thumbnails'][-1]['url'], 'https://i.pinimg.com/originals/a.gif')
        slots = [{'images': {'736x': {'url': f'https://i.pinimg.com/736x/{n}.jpg', 'width': 736, 'height': 9}}} for n in 'xyz']
        info, _ = look(url, {api: pin(carousel_data={'carousel_slots': slots})})
        self.assertEqual(pictures(info), ['x.jpg', 'y.jpg', 'z.jpg'])
        info, _ = look(url, {api: pin(videos={'video_list': {'V_720P': {'url': 'https://v.pinimg.com/a.mp4', 'width': 720, 'height': 1280}}})})
        self.assertEqual(info['formats'][0]['url'], 'https://v.pinimg.com/a.mp4')

    def test_pin_it(self):
        short, api = 'https://pin.it/abc12', 'https://www.pinterest.com/resource/PinResource/'
        pin = json.dumps({'resource_response': {'data': {'id': '5', 'title': 'Pin', 'images': {'orig': {'url': 'https://i.pinimg.com/originals/a.jpg'}}}}})
        info, _ = look(short, {short: ('https://www.pinterest.com/pin/5/sent/?invite_code=1', ''), api: pin})
        self.assertEqual(info['thumbnails'][-1]['url'], 'https://i.pinimg.com/originals/a.jpg')
        with self.assertRaises(yt_dlp.utils.DownloadError) as e:
            look(short, {short: ('https://www.pinterest.com/?show_error=true', '')})
        self.assertIn('aswany:gone', str(e.exception))

    def test_tiktok_photos_with_song(self):
        post = {'id': '7', 'desc': 'Trip', 'author': {'uniqueId': 'me'}, 'music': {'playUrl': 'https://v.tiktok.x/song.mp3'},
                'imagePost': {'images': [{'imageURL': {'urlList': [f'https://p.tiktok.x/{n}.jpeg']}, 'imageWidth': 1080, 'imageHeight': 1920} for n in (1, 2)]}}
        page = '<script id="__UNIVERSAL_DATA_FOR_REHYDRATION__" type="application/json">%s</script>' % json.dumps(
            {'__DEFAULT_SCOPE__': {'webapp.video-detail': {'statusCode': 0, 'itemInfo': {'itemStruct': post}}}})
        info, _ = look('https://www.tiktok.com/@me/photo/7', {'https://www.tiktok.com/': page})
        self.assertEqual(pictures(info), ['1.jpeg', '2.jpeg'])
        self.assertEqual([e['formats'][0]['acodec'] for e in info['entries'] if e.get('formats')], ['mp3'])


if __name__ == '__main__':
    yt_dlp.YoutubeDL({'quiet': True})
    changed = sorted(ie.__name__ for ie in plugin_ies_overrides.value)
    assert changed == ['FacebookIE', 'PinterestIE', 'RedditIE', 'TwitterIE'] and 'AswanyFacebookShareIE' in plugin_ies.value, \
        f'the add-on did not load with this engine: {changed}'
    result = unittest.main(exit=False, verbosity=1).result
    shutil.rmtree(PLUGINS, ignore_errors=True)
    sys.exit(not result.wasSuccessful())
