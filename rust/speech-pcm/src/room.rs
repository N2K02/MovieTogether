//! Bounded playback-domain reducer. Kotlin retains authenticated room ownership,
//! snapshots/wire labels, clocks, player and synchronization. No handles retained.
use jni_sys::{JNIEnv,jclass,jint,jlong,jlongArray};
const MAX_RESUME:i64=3000;

fn host(op:i32,pos:i64,revision:i64,flags:i32,wanted:bool,input:i64)->Option<Option<[i64;3]>> {
    if pos<0||revision<0||flags&!7!=0||revision==i64::MAX{return None}
    let playing=flags&1!=0;let waiting=flags&2!=0;
    let target=input.max(0);
    let (changed,next_playing)=match op{
        0=>(playing!=wanted,wanted),
        1=>(target!=pos,playing),
        2=>(playing!=wanted&&(!wanted||waiting),wanted),
        3=>(playing||waiting,false),
        4=>(playing&&target.abs_diff(pos)>=300,playing),
        _=>return None,
    };
    Some(changed.then_some([target,revision+1,next_playing as i64]))
}

// State [delay, speed bits, measuring, last jump, action, payload].
fn adapt(mut state:[i64;6],position:i64,target:i64,now:i64)->Option<[i64;6]>{
    if position<0||target<0||now<0||!(0..=MAX_RESUME).contains(&state[0])||
        state[1]<0||state[1]>u32::MAX as i64||!(0..=1).contains(&state[2]){return None}
    let mut speed=f32::from_bits(state[1] as u32);
    if !(0.94..=1.06).contains(&speed){return None}
    let ahead=position.checked_sub(target)?;
    let distance=ahead.checked_abs()?;
    if state[2]!=0{
        state[2]=0;
        if distance<MAX_RESUME{state[0]=((state[0] as f32-ahead as f32*0.7) as i64).clamp(0,MAX_RESUME)}
    }
    if distance>=1500&&now.checked_sub(state[3])?>=4000{
        state[3]=now;state[2]=1;state[1]=1f32.to_bits() as i64;
        state[4]=2;state[5]=target.checked_add(state[0])?;return Some(state)
    }
    let wanted=if distance<if speed!=1.0{25}else{80}{1.0}else{(1.0-ahead as f32/5000.0).clamp(1.0-0.06,1.0+0.06)};
    if wanted==speed||(wanted!=1.0&&(wanted-speed).abs()<0.01){
        state[4]=0;state[5]=0;
    }else{
        speed=wanted;state[1]=speed.to_bits() as i64;state[4]=1;state[5]=state[1];
    }
    Some(state)
}

// Per-viewer accepted stall times (length in slot 0, 3 slots). The host keeps
// viewer ownership and waiting membership; native decides bounded suppression.
fn stall(mut state:[i64;4],now:i64)->Option<([i64;4],bool)>{
    let n=usize::try_from(state[0]).ok()?;
    if n>3||now<0||state[1..1+n].iter().any(|&v|v<0){return None}
    let mut first=0;
    while first<n&&now.checked_sub(state[1+first])?>180000{first+=1}
    let count=n-first;
    state.copy_within(1+first..1+n,1);
    if count>=3{return Some((state,false))}
    state[1+count]=now;state[0]=(count+1) as i64;
    Some((state,true))
}

// Fixed recent roundtrips. No boxing or per-message allocations.
fn latency(mut state:[i64;10],value:i64)->Option<[i64;10]>{
    let count=usize::try_from(state[0]).ok()?;
    if count>8||!(0..=4000).contains(&value)||state[1..1+count].iter().any(|x|!(0..=4000).contains(x)){return None}
    if count==8{state.copy_within(2..9,1);state[8]=value;}
    else{state[1+count]=value;state[0]+=1;}
    let n=state[0] as usize;
    state[9]=*state[1..1+n].iter().min()? / 2;
    Some(state)
}

// SAFETY: exact typed primitive JVM array lengths, fixed stack copy, no JNI
// references or state pointers escape. Only a successful calculation writes.
unsafe fn read<const N:usize>(env:*mut JNIEnv,a:jlongArray)->Option<[i64;N]>{
    if env.is_null()||a.is_null(){return None}
    let t=unsafe{&(**env).v1_2};
    if unsafe{(t.GetArrayLength)(env,a)}!=N as jint{return None}
    let mut state=[0;N];unsafe{(t.GetLongArrayRegion)(env,a,0,N as jint,state.as_mut_ptr())};
    if unsafe{(t.ExceptionCheck)(env)}{None}else{Some(state)}
}
unsafe fn write<const N:usize>(env:*mut JNIEnv,a:jlongArray,state:[i64;N])->bool{
    let t=unsafe{&(**env).v1_2};
    unsafe{(t.SetLongArrayRegion)(env,a,0,N as jint,state.as_ptr())};
    !unsafe{(t.ExceptionCheck)(env)}
}
#[no_mangle]pub unsafe extern "system" fn Java_com_movietogether_app_watch_RoomNative_hostNative(
 env:*mut JNIEnv,_:jclass,op:jint,pos:jlong,revision:jlong,flags:jint,wanted:jint,input:jlong,out:jlongArray)->jint{
 if env.is_null()||out.is_null()||!(0..=1).contains(&wanted){return -1}
 let t=unsafe{&(**env).v1_2};if unsafe{(t.GetArrayLength)(env,out)}!=3{return -1}
 match host(op,pos,revision,flags,wanted!=0,input){
 Some(None)=>0,Some(Some(s)) if unsafe{write(env,out,s)}=>1,_=>-1}
}
#[no_mangle]pub unsafe extern "system" fn Java_com_movietogether_app_watch_RoomNative_adaptNative(
 env:*mut JNIEnv,_:jclass,state:jlongArray,position:jlong,target:jlong,now:jlong)->jint{
 let Some(s)= (unsafe{read::<6>(env,state)}).and_then(|s|adapt(s,position,target,now)) else{return -1};
 if unsafe{write(env,state,s)}{1}else{-1}
}
#[no_mangle]pub unsafe extern "system" fn Java_com_movietogether_app_watch_RoomNative_stallNative(
 env:*mut JNIEnv,_:jclass,state:jlongArray,now:jlong)->jint{
 let Some((s,accepted))= (unsafe{read::<4>(env,state)}).and_then(|s|stall(s,now)) else{return -1};
 if unsafe{write(env,state,s)}{accepted as jint}else{-1}
}
#[no_mangle]pub unsafe extern "system" fn Java_com_movietogether_app_watch_RoomNative_latencyNative(
 env:*mut JNIEnv,_:jclass,state:jlongArray,value:jlong)->jint{
 let Some(s)= (unsafe{read::<10>(env,state)}).and_then(|s|latency(s,value)) else{return -1};
 if unsafe{write(env,state,s)}{1}else{-1}
}

#[cfg(test)]mod tests{
 use super::*;
 #[test]fn host_room_authority_and_revision(){
  assert_eq!(host(0,20,1,1,false,30),Some(Some([30,2,0])));
  assert_eq!(host(2,20,1,0,true,30),Some(None));
  assert_eq!(host(2,20,1,2,true,30),Some(Some([30,2,1])));
  assert_eq!(host(3,20,1,2,false,30),Some(Some([30,2,0])));
  assert_eq!(host(4,20,1,1,true,319),Some(None));
  assert_eq!(host(4,20,1,1,true,320),Some(Some([320,2,1])));
  assert_eq!(host(0,20,i64::MAX,1,false,0),None);
  assert_eq!(host(15,20,1,1,false,0),None);
 }
 #[test]fn adaptive_hysteresis_and_jump_learning(){
  let s=[0,1f32.to_bits() as i64,0,i64::MIN/2,0,0];
  let a=adapt(s,0,2000,1).unwrap();assert_eq!(a[4..],[2,2000]);
  let b=adapt(a,1000,1200,2).unwrap();assert_eq!(b[0],140);assert_eq!(b[4],1);
  assert!(adapt(s,0,1,i64::MAX).is_some());
  assert!(adapt([0,0,0,0,0,0],1,2,0).is_none());
 }
 #[test]fn bounded_stall_and_latency(){
  let (s,a)=stall([0;4],0).unwrap();assert!(a);
  let (s,a)=stall(s,1).unwrap();assert!(a);
  let (s,a)=stall(s,2).unwrap();assert!(a);
  assert!(!stall(s,180000).unwrap().1);
  assert!(stall(s,180001).unwrap().1);
  let mut l=[0;10];for value in 0..9{l=latency(l,value*2).unwrap();}
  assert_eq!(l[0],8);assert_eq!(l[9],1);
  assert!(latency(l,4001).is_none());
 }
}
