import http from 'k6/http';
import {check} from 'k6';
import {Trend,Counter} from 'k6/metrics';
import exec from 'k6/execution';
const minutes = Number(__ENV.MIN || 0);
const delays = Array.from({length:minutes},(_,i)=>new Trend('minute_'+i,true));
const failures = Array.from({length:minutes},(_,i)=>new Counter('errors_'+i));
export const options = {
 summaryTrendStats:['avg','med','p(95)','p(99)','max','count'],
 discardResponseBodies:false,
 scenarios:{load: Number(__ENV.RATE) ? {executor:'constant-arrival-rate',rate:Number(__ENV.RATE),timeUnit:'1s',duration:__ENV.DUR,preAllocatedVUs:16,maxVUs:64,gracefulStop:'3s'} : {executor:'constant-vus',vus:Number(__ENV.VUS),duration:__ENV.DUR,gracefulStop:'3s'}}
};
export default function(){
 const res = http.get('http://127.0.0.1:18424/jpa/orders/'+__ENV.ROUTE,{timeout:'3s'});
 const ok = check(res,{'HTTP 200 + four items':r=>r.status===200 && r.body==='4'});
 if(minutes){
   const i=Math.min(minutes-1,Math.floor(exec.instance.currentTestRunDuration/60000));
   delays[i].add(res.timings.duration);
   failures[i].add(ok?0:1);
 }
}
export function handleSummary(data){return {[__ENV.LABEL+'.json']:JSON.stringify(data)};}
