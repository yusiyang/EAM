#!/usr/bin/env python3
import argparse
import json
import os
import pathlib
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

FEISHU_API = 'https://open.feishu.cn/open-apis'
SITE_URL = 'http://eam.ycoda.cn/'


def request_json(url, payload=None, token=None, method=None, timeout=15):
    headers = {'Content-Type': 'application/json; charset=utf-8'}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    body = None if payload is None else json.dumps(payload, ensure_ascii=False).encode('utf-8')
    req = urllib.request.Request(url, data=body, headers=headers, method=method or ('POST' if body else 'GET'))
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return resp.status, json.loads(resp.read().decode('utf-8'))
    except urllib.error.HTTPError as err:
        raw = err.read().decode('utf-8', 'replace')
        try:
            return err.code, json.loads(raw)
        except Exception:
            return err.code, {'code': -1, 'msg': raw[:300]}


def tenant_token(app_id, app_secret):
    last = None
    for attempt in range(3):
        try:
            status, data = request_json(FEISHU_API + '/auth/v3/tenant_access_token/internal', {'app_id': app_id, 'app_secret': app_secret}, method='POST')
            if status == 200 and data.get('code') == 0 and data.get('tenant_access_token'):
                return data['tenant_access_token']
            last = f'auth status={status} code={data.get("code")} msg={data.get("msg")}'
        except Exception as exc:
            last = f'auth {type(exc).__name__}: {exc}'
        time.sleep(attempt + 1)
    raise RuntimeError(last or 'failed to get tenant token')


def send_card(token, chat_id, card):
    payload = {'receive_id': chat_id, 'msg_type': 'interactive', 'content': json.dumps(card, ensure_ascii=False)}
    last = None
    for attempt in range(3):
        try:
            status, data = request_json(FEISHU_API + '/im/v1/messages?receive_id_type=chat_id', payload, token=token, method='POST')
            if status == 200 and data.get('code') == 0:
                return
            last = f'send status={status} code={data.get("code")} msg={data.get("msg")}'
        except Exception as exc:
            last = f'send {type(exc).__name__}: {exc}'
        time.sleep(attempt + 1)
    raise RuntimeError(last or 'failed to send message')


def git_subject():
    try:
        return subprocess.check_output(['git', 'log', '-1', '--pretty=%s'], stderr=subprocess.DEVNULL, text=True).strip()
    except Exception:
        return ''


def timing_path(key):
    base = pathlib.Path(os.environ.get('RUNNER_TEMP') or tempfile.gettempdir())
    return base / ('eam-feishu-' + key + '.start')


def elapsed_text(key):
    if not key:
        return ''
    path = timing_path(key)
    try:
        seconds = max(0, int(time.time() - float(path.read_text().strip())))
        return f'{seconds}s'
    except Exception:
        return ''


def context_block(include_commit=True):
    repo = os.environ.get('GITHUB_REPOSITORY', 'yusiyang/EAM')
    branch = os.environ.get('GITHUB_REF_NAME', '')
    sha = os.environ.get('GITHUB_SHA', '')[:7]
    actor = os.environ.get('GITHUB_ACTOR', '')
    event = os.environ.get('GITHUB_EVENT_NAME', '')
    server = os.environ.get('GITHUB_SERVER_URL', 'https://github.com').rstrip('/')
    run_id = os.environ.get('GITHUB_RUN_ID', '')
    run_url = f'{server}/{repo}/actions/runs/{run_id}' if run_id else ''
    lines = [f'**仓库** {repo}', f'**分支** `{branch}` · **提交** `{sha}`']
    if include_commit:
        subject = git_subject()
        if subject:
            lines.append(f'**提交说明** {subject}')
    lines.append(f'**触发人** {actor} · **触发方式** {event}')
    if run_url:
        lines.append(f'[查看 GitHub Actions 日志]({run_url})')
    return '\n'.join(lines)


def build_card(event, stage, outcome, key):
    status = (outcome or '').lower()
    body_parts = []
    if event == 'start':
        template, title = 'blue', 'EAM 流水线开始'
        body_parts.append(context_block(include_commit=False))
        body_parts.append('代码已推送，开始执行自动测试、构建与线上发布。')
    elif event == 'stage-start':
        template, title = 'blue', f'EAM 流水线 · {stage} 开始'
        body_parts.append(context_block())
        body_parts.append(f'当前步骤：**{stage}** 正在执行。')
    elif event == 'stage-result':
        ok = status == 'success'
        template = 'green' if ok else ('grey' if status in ('cancelled', 'skipped') else 'red')
        label = {'success': '完成', 'failure': '失败', 'cancelled': '已取消', 'skipped': '已跳过'}.get(status, status or '结束')
        title = f'EAM 流水线 · {stage} {label}'
        body_parts.append(context_block())
        duration = elapsed_text(key)
        result_line = f'步骤：**{stage}**\n结果：**{label}**'
        if duration:
            result_line += f'\n耗时：{duration}'
        body_parts.append(result_line)
    elif event == 'finish':
        if status == 'success':
            template, title, label = 'green', 'EAM 发布成功', '全部步骤完成，线上已更新'
        elif status == 'cancelled':
            template, title, label = 'grey', 'EAM 流水线已取消', '流水线被取消'
        else:
            template, title, label = 'red', 'EAM 流水线失败', '流水线执行失败，请查看日志'
        body_parts.append(context_block())
        body_parts.append(f'结果：**{label}**\n线上地址：{SITE_URL}')
    else:
        raise ValueError('unknown event: ' + event)
    body = '\n\n'.join(p for p in body_parts if p)
    return {
        'config': {'wide_screen_mode': True},
        'header': {'template': template, 'title': {'tag': 'plain_text', 'content': title}},
        'elements': [{'tag': 'div', 'text': {'tag': 'lark_md', 'content': body}}],
    }


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--event', required=True, choices=['start', 'stage-start', 'stage-result', 'finish'])
    parser.add_argument('--stage', default='')
    parser.add_argument('--outcome', default='')
    parser.add_argument('--key', default='')
    args = parser.parse_args()

    app_id = os.environ.get('FEISHU_APP_ID', '').strip()
    app_secret = os.environ.get('FEISHU_APP_SECRET', '').strip()
    chat_ids = [c.strip() for c in os.environ.get('FEISHU_CHAT_ID', '').split(',') if c.strip()]
    if not (app_id and app_secret and chat_ids):
        print('feishu-notify: missing FEISHU_APP_ID / FEISHU_APP_SECRET / FEISHU_CHAT_ID, skipped', file=sys.stderr)
        return 0

    if args.event == 'stage-start' and args.key:
        try:
            timing_path(args.key).write_text(str(time.time()))
        except Exception:
            pass

    try:
        card = build_card(args.event, args.stage, args.outcome, args.key)
        token = tenant_token(app_id, app_secret)
        for chat_id in chat_ids:
            send_card(token, chat_id, card)
        print(f'feishu-notify: sent {args.event} {args.stage} {args.outcome}'.strip())
    except Exception as exc:
        print(f'feishu-notify: failed to send notification: {exc}', file=sys.stderr)
    return 0


if __name__ == '__main__':
    sys.exit(main())
