"""
app.crawl.challenge.solve_challenge_cookie가 ixdzs8.com 봇 확인 스크립트에서 쿠키를 얻는지,
이상한 스크립트가 와도 None만 돌려주고 서버 프로세스는 멀쩡한지 검증한다.
"""

import pytest

from app.crawl import challenge

# ixdzs8.com이 2026-12-17 하루 사이에 실제로 내려준 두 스크립트. 접속 IP는 문서용 주소로 바꿨다.
MORNING_SCRIPT = (
    "(function(){var d=new Date();d.setTime(d.getTime()+86400000);"
    'var t=(882654).toString(36)+"_"+(1583867302136).toString(36);'
    'document.cookie="__cn_v="+t+"; expires="+d.toUTCString()+"; path=/; SameSite=Lax";'
    'if(document.cookie.indexOf("__cn_v=")!==-1){location.reload();}'
    'else{document.body.innerHTML="Please enable Cookies and refresh.";}})();'
)
AFTERNOON_SCRIPT = (
    '(function(){if(navigator.webdriver){document.body.innerHTML="Access denied.";return;}'
    "var d=new Date();d.setTime(d.getTime()+86400000);var s=(1449873).toString(36)+(1195).toString(36);"
    'document.cookie="__cn_v=203.0.113.7"+"_"+s+"; expires="+d.toUTCString()+"; path=/; SameSite=Lax";'
    'if(document.cookie.indexOf("__cn_v=")!==-1){location.reload();}'
    'else{document.body.innerHTML="Please enable Cookies and refresh.";}})();'
)


@pytest.mark.parametrize(
    "script, value",
    [(MORNING_SCRIPT, "ix26_k7m9p3w8"), (AFTERNOON_SCRIPT, "203.0.113.7_v2q9x7")],
)
def test_solves_real_ixdzs_scripts(script, value):
    html = f"<html><head><title>Loading...</title></head><body><script>{script}</script></body></html>"
    assert challenge.solve_challenge_cookie(html) == ("__cn_v", value)


# 무한 재귀는 V8을 프로세스째 죽일 수 있다 - 별도 프로세스라 여기서는 None으로 끝나야 한다.
@pytest.mark.parametrize("script", ["", "(((", "(function f(){f()})()", "while(true){}"])
def test_bad_script_returns_none(script, monkeypatch):
    monkeypatch.setattr(challenge, "TIMEOUT_SEC", 2)
    assert challenge.solve_challenge_cookie(f"<script>{script}</script>") is None
