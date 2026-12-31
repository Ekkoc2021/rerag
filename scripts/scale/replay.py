"""Validate trusted event continuation on another JVM, including altered request rejection."""
import uuid
from check import app, call, save, CASES


def exercise(a, b, before_resume=None):
    room = call(a, '/api/v1/conversations', {'title': 'ReRAG 功能复验'})[2]['conversationId']
    body = dict(conversationId=room, question=CASES[0]['question'], requestId=str(uuid.uuid4()), dimensions={})
    path = '/api/v1/answers/stream'
    code, _, frames, _ = call(a, path, body)
    if code != 200 or not any(event == 'delta' for _, event, _ in frames):
        return [dict(test='initial', status=code, ok=False,
                     events=[ev for _,ev,_ in frames] if code==200 else [])]
    turn = next(d['id'] for _, event, d in frames if event=='open')
    cursor = next(i for i, event, _ in frames if event=='delta')
    hdr = {'X-Rerag-Turn': turn, 'Last-Event-ID': str(cursor)}
    if before_resume:
        before_resume()
    status, _, rest, _ = call(b, path, body, headers=hdr)
    changed = call(b, path, dict(body, question=CASES[1]['question']), headers=hdr)[0]
    mismatch = call(b, path, body, headers={**hdr, 'X-Rerag-Mode': 'DEEP'})[0]
    return [dict(test='resume on peer', cursor=cursor, received=len(rest), status=status,
                 ok=status==200 and rest==[row for row in frames if row[0]>cursor] and rest[-1][1]=='final'),
            dict(test='changed body', status=changed, ok=changed==404),
            dict(test='changed mode', status=mismatch, ok=mismatch==404)]


if __name__ == '__main__':
    with app(18663) as a, app(18673) as b:
        save('63/functional.json', exercise(a, b))
