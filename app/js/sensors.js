// Microphone, GPS and compass access. GPS works without internet (satellite fix);
// it just takes longer for the first fix without assisted-GPS data.

export class MicCapture {
  constructor(onSamples) {
    this.onSamples = onSamples;
    this.ctx = null;
    this.stream = null;
    this.node = null;
  }

  get sampleRate() {
    return this.ctx?.sampleRate;
  }

  async start() {
    this.stream = await navigator.mediaDevices.getUserMedia({
      audio: {
        // Phone voice processing destroys bird calls; ask for the raw signal.
        echoCancellation: false,
        noiseSuppression: false,
        autoGainControl: false,
        channelCount: 1,
      },
    });
    const Ctx = window.AudioContext || window.webkitAudioContext;
    this.ctx = new Ctx();
    if (this.ctx.state === 'suspended') await this.ctx.resume();
    const src = this.ctx.createMediaStreamSource(this.stream);
    if (this.ctx.audioWorklet) {
      await this.ctx.audioWorklet.addModule(new URL('./capture-worklet.js', import.meta.url));
      this.node = new AudioWorkletNode(this.ctx, 'capture', { numberOfInputs: 1, numberOfOutputs: 0 });
      this.node.port.onmessage = (e) => this.onSamples(e.data);
      src.connect(this.node);
    } else {
      // Fallback for older browsers.
      const sp = this.ctx.createScriptProcessor(4096, 1, 1);
      sp.onaudioprocess = (e) => this.onSamples(new Float32Array(e.inputBuffer.getChannelData(0)));
      src.connect(sp);
      sp.connect(this.ctx.destination);
      this.node = sp;
    }
  }

  async stop() {
    this.node?.disconnect();
    this.stream?.getTracks().forEach((t) => t.stop());
    if (this.ctx) await this.ctx.close();
    this.ctx = null;
    this.stream = null;
    this.node = null;
  }
}

export class GpsTracker {
  constructor(onUpdate) {
    this.onUpdate = onUpdate;
    this.last = null;
    this.watchId = null;
    this.error = null;
  }

  start() {
    if (!('geolocation' in navigator)) {
      this.error = 'Geolocation not supported';
      this.onUpdate?.(null, this.error);
      return;
    }
    if (this.watchId !== null) return;
    this.watchId = navigator.geolocation.watchPosition(
      (p) => {
        this.last = {
          lat: p.coords.latitude,
          lon: p.coords.longitude,
          accuracy: p.coords.accuracy,
          altitude: p.coords.altitude,
          time: p.timestamp,
        };
        this.error = null;
        this.onUpdate?.(this.last, null);
      },
      (err) => {
        this.error = err.message || 'GPS error';
        this.onUpdate?.(this.last, this.error);
      },
      { enableHighAccuracy: true, maximumAge: 5000, timeout: 60000 },
    );
  }

  stop() {
    if (this.watchId !== null) navigator.geolocation.clearWatch(this.watchId);
    this.watchId = null;
  }

  // A position no older than maxAgeMs, or null.
  current(maxAgeMs = 30000) {
    if (!this.last) return null;
    return Date.now() - this.last.time <= maxAgeMs ? this.last : null;
  }
}

export class Compass {
  constructor(onHeading) {
    this.onHeading = onHeading;
    this.heading = null;
    this.absolute = false;
    this._handler = (e) => this._onEvent(e);
    this.active = false;
  }

  async start() {
    if (this.active) return true;
    const DOE = window.DeviceOrientationEvent;
    if (!DOE) return false;
    if (typeof DOE.requestPermission === 'function') {
      // iOS: must be called from a user gesture.
      const r = await DOE.requestPermission();
      if (r !== 'granted') return false;
    }
    if ('ondeviceorientationabsolute' in window) {
      window.addEventListener('deviceorientationabsolute', this._handler);
    } else {
      window.addEventListener('deviceorientation', this._handler);
    }
    this.active = true;
    return true;
  }

  stop() {
    window.removeEventListener('deviceorientationabsolute', this._handler);
    window.removeEventListener('deviceorientation', this._handler);
    this.active = false;
  }

  _onEvent(e) {
    let h = null;
    if (typeof e.webkitCompassHeading === 'number') {
      h = e.webkitCompassHeading; // iOS, already clockwise from north
      this.absolute = true;
    } else if (e.alpha !== null && (e.absolute || e.type === 'deviceorientationabsolute')) {
      h = 360 - e.alpha;
      this.absolute = true;
    } else if (e.alpha !== null) {
      h = 360 - e.alpha;
      this.absolute = false; // relative to start orientation, not north
    }
    if (h === null) return;
    // Correct for screen rotation so the heading is where the top of the phone points.
    const screenAngle = screen.orientation?.angle ?? window.orientation ?? 0;
    h = (h + screenAngle + 360) % 360;
    this.heading = h;
    this.onHeading?.(h, this.absolute);
  }
}
