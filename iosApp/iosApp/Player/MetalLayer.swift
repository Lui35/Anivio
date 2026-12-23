import Foundation
import UIKit
import CoreVideo
import Metal

class MetalLayer: CAMetalLayer {
    weak var pictureInPictureSink: PlayerPictureInPictureController?
    private let pictureInPictureLock = NSLock()
    private var consumesVideo = false
    private var presentationGeneration: UInt = 0
    private var presentationObserver: (generation: UInt, callback: (TimeInterval) -> Void)?

    var hasPresentationObserver: Bool {
        pictureInPictureLock.lock()
        defer { pictureInPictureLock.unlock() }
        return presentationObserver != nil
    }

    @discardableResult
    func observeNextPresentedDrawable(_ callback: @escaping (TimeInterval) -> Void) -> UInt {
        pictureInPictureLock.lock()
        presentationGeneration &+= 1
        presentationObserver = (presentationGeneration, callback)
        let generation = presentationGeneration
        pictureInPictureLock.unlock()
        return generation
    }

    // A PiP handoff can cancel or replace the observer while a drawable is in flight.
    func isCurrentPresentationObserver(_ generation: UInt) -> Bool {
        pictureInPictureLock.lock()
        defer { pictureInPictureLock.unlock() }
        return presentationGeneration == generation
    }

    func cancelPresentationObserver() {
        pictureInPictureLock.lock()
        presentationGeneration &+= 1
        presentationObserver = nil
        pictureInPictureLock.unlock()
    }

    override func nextDrawable() -> CAMetalDrawable? {
        pictureInPictureLock.lock()
        let generation = presentationObserver?.generation
        pictureInPictureLock.unlock()
        // Return the same drawable that MoltenVK would normally acquire.
        let drawable = super.nextDrawable()
        guard let drawable, let generation else { return drawable }
        pictureInPictureLock.lock()
        let observer = presentationObserver?.generation == generation ? presentationObserver : nil
        if observer != nil { presentationObserver = nil }
        pictureInPictureLock.unlock()
        if let observer {
            let notify: (TimeInterval) -> Void = { [weak self] time in
                DispatchQueue.main.async { [weak self] in
                    guard let self else { return }
                    self.pictureInPictureLock.lock()
                    let current = self.presentationGeneration == generation
                    self.pictureInPictureLock.unlock()
                    if current { observer.callback(time) }
                }
            }
#if targetEnvironment(simulator)
            notify(CACurrentMediaTime())
#else
            drawable.addPresentedHandler { notify($0.presentedTime) }
#endif
        }
        return drawable
    }

    @objc var nuvioPiPConsumesVideo: Bool {
        get {
            pictureInPictureLock.lock()
            defer { pictureInPictureLock.unlock() }
            return consumesVideo
        }
        set {
            pictureInPictureLock.lock()
            consumesVideo = newValue
            pictureInPictureLock.unlock()
        }
    }

    @objc func nuvioEnqueuePiPFrame(_ pixelBuffer: CVPixelBuffer, presentationTime: Double, isPictureInPictureFrame: Bool) {
        pictureInPictureSink?.submit(pixelBuffer, pts: presentationTime, isPictureInPictureFrame: isPictureInPictureFrame)
    }

    // MPV and MoltenVK reconfigure this attached layer on the video output
    // thread when restoring playback. A synchronous hop can deadlock while
    // the main thread is reading MPV properties under the same core lock.
    private func updateLayer(_ change: @escaping () -> Void) {
        if Thread.isMainThread {
            change()
        } else {
            DispatchQueue.main.async(execute: change)
        }
    }

    // A rotation or PiP transition can supersede a queued renderer resize.
    private let resizeLock = NSLock()
    private var resizeGeneration: UInt = 0

    override var drawableSize: CGSize {
        get { super.drawableSize }
        set {
            guard newValue.width >= 2, newValue.height >= 2 else { return }
            resizeLock.lock()
            resizeGeneration &+= 1
            let generation = resizeGeneration
            resizeLock.unlock()
            updateLayer {
                self.resizeLock.lock()
                let current = self.resizeGeneration == generation
                self.resizeLock.unlock()
                if current { super.drawableSize = newValue }
            }
        }
    }

    override var device: MTLDevice? {
        get { super.device }
        set { updateLayer { super.device = newValue } }
    }

    override var pixelFormat: MTLPixelFormat {
        get { super.pixelFormat }
        set { updateLayer { super.pixelFormat = newValue } }
    }

    override var framebufferOnly: Bool {
        get { super.framebufferOnly }
        set { updateLayer { super.framebufferOnly = newValue } }
    }

    override var maximumDrawableCount: Int {
        get { super.maximumDrawableCount }
        set { updateLayer { super.maximumDrawableCount = newValue } }
    }

    override var isOpaque: Bool {
        get { super.isOpaque }
        set { updateLayer { super.isOpaque = newValue } }
    }

    override var magnificationFilter: CALayerContentsFilter {
        get { super.magnificationFilter }
        set { updateLayer { super.magnificationFilter = newValue } }
    }

    override var minificationFilter: CALayerContentsFilter {
        get { super.minificationFilter }
        set { updateLayer { super.minificationFilter = newValue } }
    }

    override var colorspace: CGColorSpace? {
        get { super.colorspace }
        set { updateLayer { super.colorspace = newValue } }
    }

    override var wantsExtendedDynamicRangeContent: Bool {
        get { super.wantsExtendedDynamicRangeContent }
        set { updateLayer { super.wantsExtendedDynamicRangeContent = newValue } }
    }
}
