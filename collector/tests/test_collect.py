import calendar
import unittest
from unittest.mock import MagicMock, patch
import collect

RSS = b"""<?xml version="1.0" encoding="UTF-8"?>
<rss version="2.0" xmlns:media="http://search.yahoo.com/mrss/"><channel><title>Test</title>
<item><title>A real test article</title><link>https://huggingface.co/blog/test?utm_source=rss</link>
<description>&lt;p&gt;Feed summary about this article.&lt;/p&gt;</description>
<pubDate>Wed, 25 Nov 2026 00:30:00 GMT</pubDate><media:content url="/assets/feed.jpg" type="image/jpeg"/></item>
</channel></rss>"""

ATOM = b"""<?xml version="1.0"?><feed xmlns="http://www.w3.org/2005/Atom"><title>Test</title>
<entry><id>urn:test:1</id><title>Atom paper</title><link href="https://arxiv.org/abs/2611.00001"/>
<updated>2026-11-25T08:30:00+08:00</updated><summary>Paper abstract, not full text.</summary></entry></feed>"""

BODY = """<!doctype html><html><head><meta property="og:image" content="/images/cover.jpg"></head>
<body><nav>Ignore navigation</nav><article><h1>Research article</h1><p>""" + "This article explains a concrete approach for collecting public research information while preserving the original source and publication time. " * 8 + """</p><img src="/images/body.jpg"></article></body></html>"""

class FakeClient:
    def __init__(self, feed=RSS, fail=False):
        self.feed, self.fail = feed, fail
    def get(self, url):
        if url in [item["feed"] for item in collect.SOURCES.values()]:
            return collect.Document(url, self.feed)
        if self.fail:
            raise collect.RetrievalError("HTTP 403")
        return collect.Document(url, BODY.encode())


class CollectorTest(unittest.TestCase):
    def test_rss_date_and_feed_cover(self):
        result = collect.collect("huggingface", 1, FakeClient())
        article = result["articles"][0]
        self.assertEqual(result["status"], "success")
        self.assertEqual(article["publishedAt"], "2026-11-25T00:30:00Z")
        self.assertEqual(article["coverImageUrl"], "https://huggingface.co/assets/feed.jpg")
        self.assertEqual(article["contentStatus"], "full")
        self.assertGreater(len(article["content"]), 300)
        self.assertEqual(article["url"], "https://huggingface.co/blog/test")
        self.assertNotIn("<p>", article["content"])

    def test_atom_and_arxiv_abstract(self):
        result = collect.collect("arxiv", 1, FakeClient(ATOM))
        article = result["articles"][0]
        self.assertEqual(article["publishedAt"], "2026-11-25T00:30:00Z")
        self.assertEqual(article["contentStatus"], "summary_only")
        self.assertEqual(article["content"], "Paper abstract, not full text.")

    def test_page_relative_cover_priority(self):
        extracted = collect.extract_page(BODY.encode(), "https://huggingface.co/blog/test")
        self.assertEqual(extracted["coverImageUrl"], "https://huggingface.co/images/cover.jpg")
        no_meta = BODY.replace('<meta property="og:image" content="/images/cover.jpg">', "")
        self.assertEqual(collect.extract_page(no_meta.encode(), "https://huggingface.co/blog/test")["coverImageUrl"], "https://huggingface.co/images/body.jpg")

    def test_site_logo_falls_back_to_body_image(self):
        html = BODY.replace('/images/cover.jpg', '/images/site-logo.png')
        self.assertEqual(collect.extract_page(html.encode(), 'https://huggingface.co/blog/test')['coverImageUrl'], 'https://huggingface.co/images/body.jpg')

    def test_lazy_image_tries_data_src_after_loading_placeholder(self):
        image = '<img src="/loading.gif" data-src="/images/real-cover.jpg">'
        self.assertEqual(collect.feed_image({'summary': image}, 'https://huggingface.co/blog/test'), 'https://huggingface.co/images/real-cover.jpg')
        html = '<article>' + image + '</article>'
        self.assertEqual(collect.extract_page(html.encode(), 'https://huggingface.co/blog/test')['coverImageUrl'], 'https://huggingface.co/images/real-cover.jpg')

    def test_lazy_image_tries_data_original_after_invalid_candidates(self):
        image = '<img src="/site-logo.png" data-src="http://127.0.0.1/private.png" data-original="../images/original-cover.jpg">'
        self.assertEqual(collect.feed_image({'summary': image}, 'https://huggingface.co/blog/test'), 'https://huggingface.co/images/original-cover.jpg')
        html = '<article>' + image + '</article>'
        self.assertEqual(collect.extract_page(html.encode(), 'https://huggingface.co/blog/test')['coverImageUrl'], 'https://huggingface.co/images/original-cover.jpg')

    def test_lazy_srcset_and_later_images_are_considered(self):
        image = '<img src="/loading.gif" data-srcset="/images/cover-small.jpg 320w, /images/cover-large.jpg 1200w">'
        self.assertEqual(collect.feed_image({'summary': image}, 'https://huggingface.co/blog/test'), 'https://huggingface.co/images/cover-large.jpg')
        images = '<img src="/loading.gif"><img data-original="/images/next-cover.jpg">'
        self.assertEqual(collect.feed_image({'summary': images}, 'https://huggingface.co/blog/test'), 'https://huggingface.co/images/next-cover.jpg')

    def test_qbitai_div_article_first_image(self):
        html = '<html><meta property="og:image" content="/qbitai-logo.png"><div class="article"><img src="/head.jpg"><p><img src="https://i.qbitai.com/article-image.png"></p></div></html>'
        self.assertEqual(collect.extract_page(html.encode(), 'https://www.qbitai.com/test')['coverImageUrl'], 'https://i.qbitai.com/article-image.png')

    def test_failed_detail_keeps_feed_summary(self):
        result = collect.collect("huggingface", 1, FakeClient(fail=True))
        self.assertEqual(result["status"], "partial")
        self.assertEqual(result["articles"][0]["contentStatus"], "summary_only")
        self.assertIn("HTTP 403", result["errors"][0]["message"])

    def test_unknown_date_not_fabricated(self):
        self.assertIsNone(collect.published_at({}))
        self.assertIsNone(collect.published_at({"published": "not a date"}))

    def test_blocks_external_entities(self):
        with self.assertRaises(Exception):
            collect.parse_feed(b'<!DOCTYPE rss [<!ENTITY xxe SYSTEM "file:///etc/passwd">]><rss>&xxe;</rss>', "https://huggingface.co/blog/feed.xml")

    def test_private_url_and_scheme_rejected(self):
        with self.assertRaises(collect.RetrievalError):
            collect.normalize_url("file:///etc/passwd")
        with self.assertRaises(collect.RetrievalError):
            collect.validate_public_url("http://127.0.0.1/")
        with self.assertRaises(collect.RetrievalError):
            collect.validate_public_url("http://localhost/")
        self.assertIsNone(collect.safe_image("javascript:alert(1)", "https://huggingface.co/"))
        self.assertIsNone(collect.safe_image("http://10.0.0.1/image.jpg", "https://huggingface.co/"))

    def test_url_tracking_and_meaningful_parameters(self):
        self.assertEqual(collect.normalize_url("https://EXAMPLE.com/a?version=2&utm_campaign=x&fbclid=y#part"), "https://example.com/a?version=2")

    def test_robots_denial(self):
        client = collect.PublicClient(("huggingface.co",))
        with patch.object(client, "_request", return_value=collect.Document("https://huggingface.co/robots.txt", b"User-agent: *\nDisallow: /blog/")):
            with self.assertRaises(collect.RetrievalError):
                client._check_robots("https://huggingface.co/blog/test")

    def test_redirect_policy_checked_before_fetching_destination(self):
        session = MagicMock()
        response = MagicMock()
        response.status_code = 302
        response.headers = {'Location': '/blocked'}
        response.__enter__.return_value = response
        session.get.return_value = response
        client = collect.PublicClient(('huggingface.co',), session)
        with patch('collect.validate_public_url', side_effect=lambda value, hosts=None: value), patch.object(client, '_check_robots', side_effect=collect.RetrievalError('robots denied')):
            with self.assertRaises(collect.RetrievalError):
                client._request('https://huggingface.co/blog/test', check_redirect_policy=True)
        self.assertEqual(session.get.call_count, 1)

    def test_body_timeout_retries_and_closes_both_responses(self):
        session = MagicMock()
        client = collect.PublicClient(("arxiv.org",), session)
        url = "https://rss.arxiv.org/rss/cs.AI"
        bad, good = MagicMock(), MagicMock()
        for response in (bad, good):
            response.__enter__.return_value = response
            response.status_code = 200
            response.headers = {}
        bad.iter_content.side_effect = collect.requests.exceptions.ReadTimeout()
        good.iter_content.return_value = [b"complete feed"]
        session.get.side_effect = [bad, good]
        with patch('collect.validate_public_url', return_value=url) as policy, patch('collect.time.sleep'):
            self.assertEqual(client._request(url).body, b"complete feed")
        self.assertEqual(policy.call_count, 2)
        bad.__exit__.assert_called_once()
        good.__exit__.assert_called_once()

    def test_temporary_dns_retries_but_nonpublic_dns_stops_before_http(self):
        session = MagicMock()
        client = collect.PublicClient(("huggingface.co",), session)
        url = "https://huggingface.co/blog/feed.xml"
        with patch('collect.validate_public_url', side_effect=[
            collect.TemporaryDnsError("temporary DNS failure"),
            collect.RetrievalError("DNS resolved to a non-public address"),
        ]) as policy, patch('collect.time.sleep'):
            with self.assertRaisesRegex(collect.RetrievalError, "non-public"):
                client._request(url)
        self.assertEqual(policy.call_count, 2)
        session.get.assert_not_called()

    def test_long_retry_after_closes_response_and_prevents_immediate_retry(self):
        session = MagicMock()
        response = MagicMock()
        response.__enter__.return_value = response
        response.status_code = 429
        response.headers = {"Retry-After": "120"}
        session.get.return_value = response
        client = collect.PublicClient(("arxiv.org",), session)
        url = "https://rss.arxiv.org/rss/cs.AI"
        with patch('collect.validate_public_url', return_value=url), patch('collect.time.sleep'):
            with self.assertRaisesRegex(collect.RetrievalError, "HTTP 429"):
                client._request(url)
        session.get.assert_called_once()
        response.__exit__.assert_called_once()

    def test_timeouts_do_not_retry_forever(self):
        session = MagicMock()
        session.get.side_effect = collect.requests.exceptions.ReadTimeout()
        client = collect.PublicClient(("arxiv.org",), session)
        url = "https://rss.arxiv.org/rss/cs.AI"
        with patch('collect.validate_public_url', return_value=url), patch('collect.time.sleep'):
            with self.assertRaisesRegex(collect.RetrievalError, "after 3 attempts"):
                client._request(url)
        self.assertEqual(session.get.call_count, 3)

    def test_new_sources_catalog_and_excerpt_policy(self):
        for source_id, relative in (("openai", "/index/example"), ("deepmind", "/blog/example")):
            source = collect.SOURCES[source_id]
            self.assertEqual(collect.configured_feed_url(source_id, source["feed"]), source["feed"])
            entry = {"title": "A model release", "link": relative, "summary": "x" * 1_200}
            fake = MagicMock()
            fake.get.return_value = collect.Document(source["feed"], b"xml")
            with patch("collect.parse_feed", return_value=[entry]):
                result = collect.collect(source_id, 1, fake)
            fake.get.assert_called_once_with(source["feed"])
            self.assertEqual(result["status"], "success")
            self.assertEqual(result["articles"][0]["contentStatus"], "summary_only")
            self.assertEqual(len(result["articles"][0]["content"]), 500)
            self.assertTrue(result["articles"][0]["url"].endswith(relative))

    def test_ithome_matches_ai_before_limit_and_allows_an_empty_filtered_refresh(self):
        feed = collect.SOURCES["ithome"]["feed"]
        fake = MagicMock()
        fake.get.return_value = collect.Document(feed, b"xml")
        ordinary = {"title": "苹果手机发布", "link": "https://www.ithome.com/1/000/001.htm"}
        relevant = {"title": "面壁发布新的大模型", "link": "https://www.ithome.com/1/000/002.htm"}
        with patch("collect.parse_feed", return_value=[ordinary, relevant]):
            result = collect.collect("ithome", 1, fake)
        self.assertEqual([r["title"] for r in result["articles"]], [relevant["title"]])
        with patch("collect.parse_feed", return_value=[ordinary]):
            result = collect.collect("ithome", 1, fake)
        self.assertEqual(result["status"], "success")
        self.assertEqual(result["articles"], [])

    def test_new_source_feed_allowlist_rejects_wrong_path_and_origin(self):
        for source_id in ("ithome", "openai", "deepmind"):
            feed = collect.SOURCES[source_id]["feed"]
            self.assertEqual(collect.configured_feed_url(source_id, feed), feed)
            with self.assertRaises(collect.RetrievalError):
                collect.configured_feed_url(source_id, feed + "/other")
            with self.assertRaises(collect.RetrievalError):
                collect.configured_feed_url(source_id, "https://example.org/rss/")

    def test_feed_failure_is_reported(self):
        class Failed:
            def get(self, url): raise collect.RetrievalError("robots.txt unavailable")
        result = collect.collect("huggingface", 1, Failed())
        self.assertEqual(result["status"], "failed")
        self.assertFalse(result["articles"])
        self.assertIn("robots", result["errors"][0]["message"])

if __name__ == "__main__":
    unittest.main()

