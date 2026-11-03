import http from 'k6/http';
import exec from 'k6/execution';
import { sleep } from 'k6';
import { Counter, Rate, Trend } from 'k6/metrics';
const outcome = new Counter('business_outcomes');
const acceptedRatio = new Rate('business_accepted_ratio');
const replays = new Counter('idempotent_replays');
const errors = new Rate('unexpected_errors');
const acceptedLatency = new Trend('successful_api_duration', true);
const completion = new Trend('order_completion', true);
const pending = new Counter('orders_unfinished');
const failed = new Counter('orders_failed');
const tokens = (__ENV.ACCESS_TOKENS || '').split(',').filter(Boolean);
if (!tokens.length) throw new Error('ACCESS_TOKENS is required; use a distinct real account per participant');
const rate = Number(__ENV.RATE || 10);
export const options = {
  summaryTrendStats: ['avg','min','med','max','p(90)','p(95)','p(99)'],
  scenarios: { business: { executor:'constant-arrival-rate', rate, timeUnit:'1s', duration:__ENV.DURATION || '10m', preAllocatedVUs:Number(__ENV.PREALLOCATED_VUS || 50), maxVUs:Number(__ENV.MAX_VUS || 200) } },
  thresholds: { business_accepted_ratio:[`rate>${__ENV.MIN_ACCEPTED_RATIO || '0.9'}`], unexpected_errors:['rate<0.01'], successful_api_duration:['p(95)<500','p(99)<1000'], order_completion:['p(95)<5000'], orders_unfinished:['count==0'], orders_failed:['count==0'], idempotent_replays:['count==0'], dropped_iterations:['count==0'] },
};
export default function () {
  pending.add(0);
  failed.add(0); replays.add(0);
  const kind = __ENV.KIND || 'seckill';
  const index=exec.scenario.iterationInTest;
  if (kind==='seckill' && index>=tokens.length) exec.test.abort('Seckill requires a fresh participant token for every iteration');
  const token = tokens[index%tokens.length];
  const headers = {Authorization:`Bearer ${token}`, 'Content-Type':'application/json'};
  const order = `${__ENV.RUN_ID || 'run'}-${__VU}-${__ITER}`;
  const root = __ENV.BASE_URL || 'http://localhost:8089';
  const path = kind === 'gift' ? `/api/v1/live/rooms/${__ENV.ROOM_ID}/gifts` : `/api/v1/activities/${__ENV.ACTIVITY_ID}/seckill`;
  const body = kind === 'gift' ? {clientOrderNo:order,giftCode:__ENV.GIFT_CODE,quantity:1} : {clientOrderNo:order};
  const begin = Date.now();
  const res = http.post(root+path,JSON.stringify(body),{headers,tags:{operation:kind},timeout:'5s'});
  let data; try { data=res.json(); } catch (_) { /* classified below */ }
  const success = res.status===200 && data && data.success;
  const business = [400,409].includes(res.status) && data && data.success===false;
  outcome.add(1,{outcome:success?'accepted':res.status===429?'limited':business?'business_rejected':'system_error'});
  acceptedRatio.add(!!success);
  errors.add(!success && res.status!==429 && !business);
  if (!success) return;
  acceptedLatency.add(res.timings.duration);
  const orderNo=data.data.orderNo;
  if (orderNo!==order) { replays.add(1); return; }
  const orderPath=kind==='gift' ? '/api/v1/gift-orders/' : '/api/v1/activity-orders/';
  let finalStatus=data.data.status;
  for (let n=0; n<60 && finalStatus==='PENDING'; n++) {
    sleep(0.5);
    const poll=http.get(root+orderPath+encodeURIComponent(orderNo),{headers,tags:{operation:'order_poll'},timeout:'5s'});
    if (poll.status===200) { try { finalStatus=poll.json().data.status; } catch (_) { /* keep pending */ } }
  }
  if (finalStatus==='PENDING') pending.add(1);
  else if (finalStatus==='SUCCESS') completion.add(Date.now()-begin);
  else failed.add(1,{status:finalStatus});
}
