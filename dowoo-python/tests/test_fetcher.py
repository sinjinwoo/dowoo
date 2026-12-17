from app.crawl.fetcher import _extract_challenge_cookie

# ixdzs8.com이 본문 대신 실제로 내려준 챌린지 페이지의 스크립트 부분(2026-12-17).
IXDZS_CHALLENGE_HTML = (
    "<title>Loading...</title></head><body><script>(function(){var d=new Date();"
    "d.setTime(d.getTime()+86400000);"
    'var t=(882654).toString(36)+"_"+(1583867302136).toString(36);'
    'document.cookie="__cn_v="+t+"; expires="+d.toUTCString()+"; path=/; SameSite=Lax";'
    'if(document.cookie.indexOf("__cn_v=")!==-1){location.reload();}})();</script></body></html>'
)


def test_extracts_ixdzs_challenge_cookie():
    assert _extract_challenge_cookie(IXDZS_CHALLENGE_HTML) == ("__cn_v", "ix26_k7m9p3w8")


def test_ignores_normal_chapter_page():
    assert _extract_challenge_cookie("<article><h3>第一章</h3><section><p>乌云</p></section></article>") is None
